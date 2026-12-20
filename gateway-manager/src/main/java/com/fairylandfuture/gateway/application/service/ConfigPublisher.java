package com.fairylandfuture.gateway.application.service;

import com.fairylandfuture.gateway.application.contract.result.ProxyStatus;
import com.fairylandfuture.gateway.common.enums.ErrorCode;
import com.fairylandfuture.gateway.common.exception.DomainException;
import com.fairylandfuture.gateway.common.exception.ProxyUnavailableException;
import com.fairylandfuture.gateway.common.support.Elapsed;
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
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.function.Predicate;
import java.util.function.Supplier;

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
            proxy.apply(snapshot());
            log.info("配置已下发,等待其他修改 {} ms,处理 {} ms",
                    Elapsed.millisBetween(start, locked), Elapsed.millisSince(locked));
            return result;
        }));
    }

    /**
     * 在后台保存不能丢的修改,例如刚签好的证书:丢了只能重新向证书机构申请,会消耗签发额度。与 change 的区别:
     * 排队不限时间,没有调用方在等;Kong 没有响应时照常提交,由 {@link #reconcile} 补发。
     * Kong 明确拒绝时仍然回滚并抛出异常:被拒绝的内容留在配置里,之后的所有修改都会被拒绝。
     *
     * @return Kong 是否已经加载。false 表示已经保存,等待补发
     */
    public boolean changeDurably(Runnable change) {
        long start = System.nanoTime();
        return Boolean.TRUE.equals(queue.runWithoutLimit(() -> transaction.execute(status -> {
            lock.acquire();
            long locked = System.nanoTime();
            change.run();
            constraints.check();
            try {
                proxy.apply(snapshot());
            } catch (ProxyUnavailableException e) {
                log.warn("Kong 没有响应,修改照常保存,由自动修复补发:{}", e.getMessage());
                return false;
            }
            log.info("配置已下发,等待其他修改 {} ms,处理 {} ms",
                    Elapsed.millisBetween(start, locked), Elapsed.millisSince(locked));
            return true;
        })));
    }

    /**
     * 处理超时但实际已生效、提交前断电、Kong 被重启等情况。
     */
    public void reconcile() {
        try {
            queue.run(() -> transaction.execute(status -> {
                lock.acquire();
                proxy.reconcile(snapshot());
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

    private ProxyConfiguration snapshot() {
        return snapshot(PluginSnapshot.of(plugins.findAll()));
    }

    private ProxyConfiguration snapshot(PluginSnapshot pluginSnapshot) {
        List<SiteDomain> allSites = sites.findAll();
        return new ProxyConfiguration(upstreams.findAll(), allSites, resolver.resolveAll(pluginSnapshot, allSites),
                accessKeys.findAllWithSecret(), certificates.findAll(), adminDomain);
    }
}
