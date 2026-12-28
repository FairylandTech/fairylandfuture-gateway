package com.fairylandfuture.gateway.domain.model.certificate.valueobject;

import com.fairylandfuture.gateway.common.enums.CertificateState;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.time.Instant;

/**
 * 证书的当前状态。续期失败但旧证书仍有效时,state 是 ACTIVE,同时 lastError 有值。
 */
@Getter
@AllArgsConstructor
public class CertificateStatus {

    private final String domain;
    private final Instant expiresAt;
    private final Instant nextAttemptAt;
    private final String lastError;
    private final Instant lastAttemptAt;
    /**
     * 域名还没有解析到本网关,没有向证书机构申请。这时 lastError 是解析情况,不算失败。
     */
    private final boolean waitingDns;

    public CertificateState getState() {
        if (expiresAt != null) {
            return expiresAt.isAfter(Instant.now()) ? CertificateState.ACTIVE : CertificateState.EXPIRED;
        }
        return lastError == null || waitingDns ? CertificateState.PENDING : CertificateState.FAILED;
    }
}
