package com.fairylandfuture.gateway.domain.port;

import com.fairylandfuture.gateway.common.exception.CertificateAuthorityException;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.IssuedCertificate;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.RenewalWindow;

import java.security.cert.X509Certificate;
import java.util.Optional;

/**
 * 证书机构。出错时抛出 {@link CertificateAuthorityException}。
 */
public interface CertificateAuthority {

    /**
     * 证书机构的地址,用来区分测试环境和正式环境签发的证书。
     */
    String directory();

    /**
     * 是否已同意证书机构的服务条款。不同意时不申请证书。
     */
    boolean termsAgreed();

    /**
     * replaced 是要续期的旧证书,首次签发时为 null。
     */
    IssuedCertificate issue(String domain, X509Certificate replaced) throws InterruptedException;

    /**
     * 建议的续期时间段。证书机构不支持时返回空。
     */
    Optional<RenewalWindow> suggestRenewal(X509Certificate certificate);
}
