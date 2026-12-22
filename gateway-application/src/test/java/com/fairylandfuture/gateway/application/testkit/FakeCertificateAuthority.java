package com.fairylandfuture.gateway.application.testkit;

import com.fairylandfuture.gateway.common.exception.CertificateAuthorityException;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.IssuedCertificate;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.RenewalWindow;
import com.fairylandfuture.gateway.domain.port.CertificateAuthority;

import java.security.cert.X509Certificate;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 代替 ACME 证书机构。默认已同意服务条款,每次申请都签发一张 90 天的证书,建议在 59 到 61 天后续期。
 */
public final class FakeCertificateAuthority implements CertificateAuthority {

    /**
     * {@link #unreachable} 里的域名验证失败的原因。
     */
    public static final String UNREACHABLE = "域名验证失败:Connection refused";
    /**
     * {@link #rateLimited} 时拒绝签发的原因。
     */
    public static final String RATE_LIMITED = "too many certificates already issued";

    /**
     * 这些域名的验证会失败。
     */
    public final Set<String> unreachable = ConcurrentHashMap.newKeySet();
    private final List<String> issued = new CopyOnWriteArrayList<>();
    private final List<X509Certificate> replaced = new CopyOnWriteArrayList<>();
    public volatile String directory = "acme://fake";
    public volatile boolean termsAgreed = true;
    /**
     * 超过签发频率:每次申请都失败,并要求 {@link #retryAfter} 之后再试。
     */
    public volatile boolean rateLimited;
    public volatile Duration retryAfter = Duration.ofDays(2);
    /**
     * 签发的证书的有效期。
     */
    public volatile Duration validity = Duration.ofDays(90);
    /**
     * 建议的续期时间段。renewalStart 为 null 表示证书机构不支持,由 manager 按有效期计算。
     */
    public volatile Instant renewalStart = Instant.now().plus(Duration.ofDays(59));
    public volatile Instant renewalEnd = Instant.now().plus(Duration.ofDays(61));
    /**
     * 查询建议的续期时间时出错。
     */
    public volatile boolean renewalInfoFails;
    /**
     * 每次申请开始时执行,可以抛出异常,也可以在里面修改数据,模拟签发途中发生的事。
     */
    public volatile IssueHook beforeIssue = domain -> {
    };

    @Override
    public String directory() {
        return directory;
    }

    @Override
    public boolean termsAgreed() {
        return termsAgreed;
    }

    @Override
    public IssuedCertificate issue(String domain, X509Certificate replaced) throws InterruptedException {
        beforeIssue.run(domain);
        if (unreachable.contains(domain)) {
            throw new CertificateAuthorityException(UNREACHABLE, null, null);
        }
        if (rateLimited) {
            throw new CertificateAuthorityException(RATE_LIMITED, Instant.now().plus(retryAfter), null);
        }
        if (replaced != null) {
            this.replaced.add(replaced);
        }
        Instant now = Instant.now();
        IssuedCertificate certificate = TestCertificates.issue(domain, now, now.plus(validity));
        issued.add(domain);
        return certificate;
    }

    @Override
    public Optional<RenewalWindow> suggestRenewal(X509Certificate certificate) {
        if (renewalInfoFails) {
            throw new CertificateAuthorityException("查询续期时间失败", null, null);
        }
        return renewalStart == null ? Optional.empty() : Optional.of(new RenewalWindow(renewalStart, renewalEnd));
    }

    /**
     * 签发成功的域名,按签发的顺序,续期的重复出现。
     */
    public List<String> issued() {
        return List.copyOf(issued);
    }

    /**
     * 续期时带上的旧证书。首次签发、旧证书属于其他证书机构时没有。
     */
    public List<X509Certificate> replaced() {
        return List.copyOf(replaced);
    }

    /**
     * 签发途中执行的操作。
     */
    public interface IssueHook {

        void run(String domain) throws InterruptedException;
    }
}
