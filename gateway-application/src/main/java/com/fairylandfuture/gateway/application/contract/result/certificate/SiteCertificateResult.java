package com.fairylandfuture.gateway.application.contract.result.certificate;

import com.fairylandfuture.gateway.common.enums.CertificateState;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.CertificateStatus;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.SiteCertificateStatus;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.time.Instant;

/**
 * 跨站点查询时的一条证书状态,带有它所属的站点。id 用来翻页。
 */
@Getter
@AllArgsConstructor
public class SiteCertificateResult {

    private final long id;
    private final long siteId;
    private final String siteName;
    private final String owner;
    private final String domain;
    private final CertificateState state;
    private final Instant expiresAt;
    private final Instant nextAttemptAt;
    private final String lastError;

    public static SiteCertificateResult of(SiteCertificateStatus certificate) {
        CertificateStatus status = certificate.getStatus();
        return new SiteCertificateResult(certificate.getId(), certificate.getSiteId(), certificate.getSiteName(),
                certificate.getOwnerName(), status.getDomain(), status.getState(), status.getExpiresAt(),
                status.getNextAttemptAt(), status.getLastError());
    }
}
