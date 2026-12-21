package com.fairylandfuture.gateway.common.exception;

import lombok.Getter;

import java.time.Instant;

/**
 * 证书机构拒绝签发、域名验证失败或无法连接。message 会返回给调用方。
 */
@Getter
public class CertificateAuthorityException extends RuntimeException {

    /**
     * 证书机构要求在此之后再试,没有要求时为 null。
     */
    private final Instant retryAfter;

    public CertificateAuthorityException(String message, Instant retryAfter, Throwable cause) {
        super(message, cause);
        this.retryAfter = retryAfter;
    }
}
