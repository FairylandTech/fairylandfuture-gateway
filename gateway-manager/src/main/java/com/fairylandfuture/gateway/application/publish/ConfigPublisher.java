package com.fairylandfuture.gateway.application.publish;

import com.fairylandfuture.gateway.application.contract.result.system.ProxyStatus;
import com.fairylandfuture.gateway.common.enums.ErrorCode;
import com.fairylandfuture.gateway.common.exception.DomainException;
import com.fairylandfuture.gateway.common.exception.ProxyFileException;
import com.fairylandfuture.gateway.common.exception.ProxyRejectedException;
import com.fairylandfuture.gateway.common.exception.ProxyUnavailableException;
import com.fairylandfuture.gateway.common.support.Elapsed;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.UnconfirmedCertificate;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.PluginSnapshot;
import com.fairylandfuture.gateway.domain.model.proxy.valueobject.ProxyConfiguration;
import com.fairylandfuture.gateway.domain.model.site.SiteDomain;
import com.fairylandfuture.gateway.domain.model.site.valueobject.AdminHost;
import com.fairylandfuture.gateway.domain.port.ChangeLock;
import com.fairylandfuture.gateway.domain.port.DeferredConstraints;
import com.fairylandfuture.gateway.domain.port.ProxyServer;
import com.fairylandfuture.gateway.domain.repository.CertificateRepository;
import com.fairylandfuture.gateway.domain.repository.PluginRepository;
import com.fairylandfuture.gateway.domain.repository.SiteKeyRepository;
import com.fairylandfuture.gateway.domain.repository.SiteRepository;
import com.fairylandfuture.gateway.domain.repository.UpstreamRepository;
import com.fairylandfuture.gateway.domain.service.PluginResolver;
import com.fairylandfuture.gateway.domain.service.RenewalPolicy;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * 保证数据库、Kong 和 kong.yml 三者一致。数据库是唯一的数据来源。
 * 修改依次执行:先在进程内排队,轮到自己时才开始事务,再取数据库的咨询锁作为额外保护。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ConfigPublisher {

    private final TransactionTemplate transaction;
    private final ChangeLock lock;
    private final DeferredConstraints constraints;
    private final UpstreamRepository upstreams;
    private final SiteRepository sites;
    private final SiteKeyRepository accessKeys;
    private final CertificateRepository certificates;
    private final PluginRepository plugins;
    private final PluginResolver resolver;
    private final AdminHost adminDomain;
    private final ProxyServer proxy;
    private final ChangeQueue queue = new ChangeQueue(ChangeQueue.MAX_WAIT);

    /**
     * 执行一次修改并让它在 Kong 生效。所有影响 Kong 配置的修改都要经过这里。
     * 修改失败或 Kong 不接受时,数据库回滚并抛出异常。
     * 排队超过 {@link ChangeQueue#MAX_WAIT} 时不执行,抛出 {@link DomainException.Type#UNAVAILABLE}。
     */
    public <T> T change(Supplier<T> change) {
        return change(change, result -> true);
    }

    /**
     * changed 用修改的结果判断有没有实际改动,没有时不重新下发。
     */
    public <T> T change(Supplier<T> change, Predicate<T> changed) {
        long start = System.nanoTime();
        // 排队时不占用数据库连接,轮到自己才开始事务
        return queue.run(() -> transaction.execute(status -> {
            lock.acquire();
            long locked = System.nanoTime();
            T result = change.get();
            // 约束冲突要在下发前发现,不能等到提交
            constraints.check();
            if (!changed.test(result)) {
                return result;
            }
            publish(proxy::apply);
            log.info("配置已下发,等待其他修改 {} ms,处理 {} ms",
                    Elapsed.millisBetween(start, locked), Elapsed.millisSince(locked));
            return result;
        }));
    }

    /**
     * 在后台保存不能丢的修改,例如刚签好的证书:丢了只能重新向证书机构申请,会消耗签发额度。与 change 的区别:
     * 排队不限时间,没有调用方在等;Kong 没有响应,或者写不了 kong.yml 时照常提交,由 {@link #reconcile} 补上。
     * Kong 拒绝的是还没确认的证书(包括这次保存的)时,换回原来的证书后照常提交;
     * 去掉这些证书后仍然拒绝时回滚并抛出异常。
     */
    public DurableChange changeDurably(Runnable change) {
        long start = System.nanoTime();
        return queue.runWithoutLimit(() -> transaction.execute(status -> {
            lock.acquire();
            long locked = System.nanoTime();
            change.run();
            constraints.check();
            Set<String> rejected;
            try {
                rejected = publish(proxy::apply);
            } catch (ProxyUnavailableException e) {
                log.warn("Kong 没有响应,修改照常保存,由自动修复补发:{}", e.getMessage());
                return DurableChange.DEFERRED;
            } catch (ProxyFileException e) {
                log.error("Kong 已经加载新配置,但没能写入 kong.yml,修改照常保存,由自动修复补写", e);
                return DurableChange.DEFERRED;
            }
            log.info("配置已下发,等待其他修改 {} ms,处理 {} ms",
                    Elapsed.millisBetween(start, locked), Elapsed.millisSince(locked));
            return new DurableChange(true, rejected);
        }));
    }

    /**
     * 处理超时但实际已生效、提交前断电、Kong 被重启等情况。
     */
    public void reconcile() {
        try {
            queue.run(() -> transaction.execute(status -> {
                lock.acquire();
                publish(proxy::reconcile);
                return null;
            }));
        } catch (ProxyUnavailableException e) {
            log.warn("无法连接 Kong,稍后重试:{}", e.getMessage());
        } catch (DomainException e) {
            if (e.getCode() != ErrorCode.CHANGE_QUEUE_TIMEOUT) {
                throw e;
            }
            log.warn("排队的修改太多,这次不检查 Kong 的配置,稍后重试");
        }
    }

    public ProxyStatus status() {
        try {
            return new ProxyStatus(true, proxy.isInSync(snapshot()));
        } catch (ProxyUnavailableException e) {
            log.warn("查询状态时无法连接 Kong:{}", e.getMessage());
            return new ProxyStatus(false, false);
        }
    }

    /**
     * 用假设的插件设置生成完整配置,检查能否下发,不发送,也不加锁。用于预览。
     */
    public void check(PluginSnapshot hypothetical) {
        proxy.check(snapshot(hypothetical));
    }

    /**
     * 把当前的数据交给 Kong。成功后当前的证书都已被 Kong 接受。
     *
     * @return Kong 拒绝、已经换回原来证书的域名
     */
    private Set<String> publish(Consumer<ProxyConfiguration> deliver) {
        ProxyConfiguration configuration = snapshot();
        Set<String> rejected = Set.of();
        try {
            deliver.accept(configuration);
        } catch (ProxyRejectedException e) {
            rejected = dropRejectedCertificates(configuration, deliver, e);
        }
        certificates.confirmAll();
        return rejected;
    }

    /**
     * Kong 没有响应时保存的证书还没有经过 Kong 的检查。Kong 恢复后拒绝它时,如果留在配置里,
     * 之后的所有修改和自动修复都会被拒绝,所以换回原来的证书。
     * <p>
     * Kong 只说配置无效,不说是哪张证书(详细错误可能带有私钥,不读取)。先换回全部待确认的证书,
     * Kong 接受了才说明问题出在它们身上,否则抛出原来的异常,什么都不改。待确认的证书通常只有一张;
     * 有多张时逐张加回去试,Kong 最后加载的就是保留下来的证书。
     * 自动修复时,换回后的配置如果就是 Kong 正在使用的,不再提交,同样算作接受:Kong 的检查结果是确定的。
     */
    private Set<String> dropRejectedCertificates(ProxyConfiguration configuration,
                                                 Consumer<ProxyConfiguration> deliver,
                                                 ProxyRejectedException rejection) {
        List<UnconfirmedCertificate> unconfirmed = certificates.findUnconfirmed();
        if (unconfirmed.isEmpty() || rejectionOf(deliver, configuration.withPreviousCertificates(unconfirmed)) != null) {
            throw rejection;
        }
        Map<UnconfirmedCertificate, String> rejected = new LinkedHashMap<>();
        if (unconfirmed.size() == 1) {
            rejected.put(unconfirmed.getFirst(), rejection.getMessage());
        } else {
            unconfirmed.forEach(certificate -> rejected.put(certificate, rejection.getMessage()));
            for (UnconfirmedCertificate candidate : unconfirmed) {
                List<UnconfirmedCertificate> others = rejected.keySet().stream()
                        .filter(certificate -> certificate != candidate).toList();
                ProxyRejectedException again = rejectionOf(deliver, configuration.withPreviousCertificates(others));
                if (again == null) {
                    rejected.remove(candidate);
                } else {
                    rejected.put(candidate, again.getMessage());
                }
            }
        }
        rejected.forEach((certificate, reason) -> {
            String domain = certificate.getDomain();
            String error = certificate.hasPrevious()
                    ? "Kong 拒绝了新的证书,继续使用原来的证书:" + reason
                    : "Kong 拒绝了这张证书,没有使用:" + reason;
            Instant next = Instant.now().plus(RenewalPolicy.backoff(certificates.countFailures(domain)));
            certificates.rejectUnconfirmed(domain, error, next);
            log.warn("{} 的证书被 Kong 拒绝,{} 重新申请:{}", domain, next, error);
        });
        return rejected.keySet().stream().map(UnconfirmedCertificate::getDomain).collect(Collectors.toSet());
    }

    /**
     * Kong 接受时返回 null。
     */
    private static ProxyRejectedException rejectionOf(Consumer<ProxyConfiguration> deliver,
                                                      ProxyConfiguration configuration) {
        try {
            deliver.accept(configuration);
            return null;
        } catch (ProxyRejectedException e) {
            return e;
        }
    }

    private ProxyConfiguration snapshot() {
        return snapshot(PluginSnapshot.of(plugins.findAll()));
    }

    private ProxyConfiguration snapshot(PluginSnapshot pluginSnapshot) {
        List<SiteDomain> allSites = sites.findAll();
        return new ProxyConfiguration(upstreams.findAll(), allSites, resolver.resolveAll(pluginSnapshot, allSites),
                accessKeys.findAllWithSecret(), certificates.findAll(), adminDomain);
    }

    /**
     * {@link #changeDurably} 的结果。
     */
    @Getter
    @AllArgsConstructor(access = AccessLevel.PRIVATE)
    public static final class DurableChange {

        private static final DurableChange DEFERRED = new DurableChange(false, Set.of());

        /**
         * 是否已经完整下发。false 表示已经保存,Kong 或 kong.yml 还不是最新的,等待自动修复。
         */
        private final boolean delivered;
        /**
         * Kong 拒绝、已经换回原来证书的域名。
         */
        private final Set<String> rejectedCertificates;

        public boolean isRejected(String domain) {
            return rejectedCertificates.contains(domain);
        }
    }
}
