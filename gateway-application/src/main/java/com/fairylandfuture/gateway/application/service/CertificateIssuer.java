package com.fairylandfuture.gateway.application.service;

import com.fairylandfuture.gateway.application.publish.ConfigPublisher;
import com.fairylandfuture.gateway.common.exception.CertificateAuthorityException;
import com.fairylandfuture.gateway.common.exception.ProxyRejectedException;
import com.fairylandfuture.gateway.common.support.Pem;
import com.fairylandfuture.gateway.common.trace.Trace;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.IssuedCertificate;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.RenewalCandidate;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.RenewalWindow;
import com.fairylandfuture.gateway.domain.model.site.valueobject.AdminHost;
import com.fairylandfuture.gateway.domain.model.site.valueobject.DomainName;
import com.fairylandfuture.gateway.domain.port.CertificateAuthority;
import com.fairylandfuture.gateway.domain.port.DomainResolver;
import com.fairylandfuture.gateway.domain.repository.CertificateRepository;
import com.fairylandfuture.gateway.domain.service.DnsPolicy;
import com.fairylandfuture.gateway.domain.service.RenewalPolicy;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.security.cert.X509Certificate;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 在后台逐个签发和续期证书。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CertificateIssuer {

    private static final int DNS_THREADS = 16;

    private final CertificateRepository certificates;
    private final CertificateAuthority authority;
    private final ConfigPublisher publisher;
    private final AdminHost adminDomain;
    private final DnsPolicy dns;
    private final DomainResolver resolver;
    private final AtomicBoolean running = new AtomicBoolean();

    @PostConstruct
    void logStatus() {
        if (authority.termsAgreed()) {
            log.info("证书机构:{}", authority.directory());
        } else {
            log.warn("没有启用证书签发。同意证书机构的服务条款后,设置 ACME_TERMS_AGREED=true");
        }
    }

    /**
     * 上一轮还没结束时不做任何事。签发可能要几分钟,放到单独的线程,不占用定时任务的线程。
     */
    public void runInBackground() {
        if (authority.termsAgreed() && running.compareAndSet(false, true)) {
            Thread.ofVirtual().name("certificates").start(() -> {
                try (var _ = Trace.start()) {
                    runSafely();
                } finally {
                    running.set(false);
                }
            });
        }
    }

    private void runSafely() {
        try {
            runOnce();
        } catch (RuntimeException e) {
            log.error("证书任务出错,稍后重试", e);
        }
    }

    public void runOnce() {
        certificates.createMissing(adminDomain.getName().map(DomainName::getValue).orElse(null));
        certificates.findRenewalCandidates(
                        authority.directory(), Instant.now().minus(RenewalPolicy.CHECK_INTERVAL))
                .forEach(this::updateRenewalTime);
        withCorrectDns(certificates.findDue(authority.directory(), Instant.now().minus(RenewalPolicy.MIN_RETRY_INTERVAL)))
                .forEach(this::issue);
    }

    /**
     * 只留下已经解析到本网关的域名,其他的过一段时间再检查。没有解析好时申请一定会失败,还会消耗证书机构的失败次数。
     */
    private List<String> withCorrectDns(List<String> domains) {
        if (!dns.isEnabled()) {
            return domains;
        }
        Map<String, String> problems = new ConcurrentHashMap<>();
        // 查询失败可能要等待很久,同时查询,避免一批没有解析的域名拖慢其他域名
        try (var pool = Executors.newFixedThreadPool(DNS_THREADS, Thread.ofVirtual().name("dns-", 0).factory())) {
            domains.forEach(domain -> pool.execute(() ->
                    dns.findProblem(resolver.resolve(domain)).ifPresent(problem -> problems.put(domain, problem))));
        }
        problems.forEach((domain, problem) -> {
            certificates.saveWaitingForDns(domain, problem, Instant.now().plus(RenewalPolicy.DNS_CHECK_INTERVAL));
            log.info("{} 暂不申请证书:{}", domain, problem);
        });
        return domains.stream().filter(domain -> !problems.containsKey(domain)).toList();
    }

    private void issue(String domain) {
        if (!certificates.markAttempt(domain, Instant.now().plus(RenewalPolicy.MIN_RETRY_INTERVAL))) {
            return; // 前面的域名签发时间较长,这个域名可能已经移除
        }
        try {
            X509Certificate replaced = certificates.findChain(domain, authority.directory())
                    .map(Pem::parseCertificate).orElse(null);
            log.info("开始{} {} 的证书", replaced == null ? "申请" : "续期", domain);
            IssuedCertificate issued = authority.issue(domain, replaced);
            X509Certificate leaf = issued.leaf();
            Instant expiresAt = leaf.getNotAfter().toInstant();
            Instant renewAt = RenewalPolicy.firstRenewal(domain, leaf, suggestRenewal(domain, leaf));
            // Kong 没有响应或写不了 kong.yml 时证书照常保存,不算失败:回滚后只能重新签发
            ConfigPublisher.DurableChange saved = publisher.changeDurably(
                    () -> certificates.saveIssued(issued, authority.directory(), expiresAt, renewAt));
            if (saved.isRejected(domain)) {
                return; // 已经换回原来的证书并记了一次失败
            }
            if (saved.isDelivered()) {
                log.info("{} 的证书已签发,{} 到期,计划 {} 续期", domain, expiresAt, renewAt);
            } else {
                log.warn("{} 的证书已签发并保存,{} 到期,计划 {} 续期。配置还没有完整下发,由自动修复补上",
                        domain, expiresAt, renewAt);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            fail(domain, "签发被中断", null);
        } catch (CertificateAuthorityException e) {
            fail(domain, e.getMessage(), e.getRetryAfter());
        } catch (ProxyRejectedException e) {
            // 去掉这张证书后 Kong 仍然拒绝,问题不在证书,但只能回滚
            fail(domain, "证书已签发,但 Kong 拒绝了新的配置,没有保存:" + e.getMessage(), null);
        } catch (RuntimeException e) {
            log.error("{} 的证书签发出现未预期的错误", domain, e);
            fail(domain, "内部错误,详情见 manager 日志", null);
        }
    }

    /**
     * retryAfter 是证书机构要求的时间,没有要求时为 null。
     * 有要求时不按失败次数拉长间隔:一次绑定大量域名会超过签发频率,排在后面的域名并没有问题。
     */
    private void fail(String domain, String message, Instant retryAfter) {
        Instant next = Instant.now().plus(retryAfter == null
                ? RenewalPolicy.backoff(certificates.countFailures(domain)) : RenewalPolicy.MIN_RETRY_INTERVAL);
        if (retryAfter != null && retryAfter.isAfter(next)) {
            next = retryAfter;
        }
        certificates.saveFailure(domain, message, next);
        log.warn("{} 的证书签发失败,{} 重试:{}", domain, next, message);
    }

    private void updateRenewalTime(RenewalCandidate candidate) {
        String domain = candidate.getDomain();
        Instant renewAt = null;
        try {
            renewAt = authority.suggestRenewal(Pem.parseCertificate(candidate.getChain()))
                    .map(window -> window.pointFor(domain)).orElse(null);
        } catch (RuntimeException e) {
            log.warn("查询 {} 的建议续期时间失败,沿用原计划:{}", domain, e.getMessage());
        }
        certificates.saveRenewalCheck(domain, renewAt);
    }

    private Optional<RenewalWindow> suggestRenewal(String domain, X509Certificate leaf) {
        try {
            return authority.suggestRenewal(leaf);
        } catch (RuntimeException e) {
            log.warn("查询 {} 的建议续期时间失败,按有效期计算:{}", domain, e.getMessage());
            return Optional.empty();
        }
    }
}
