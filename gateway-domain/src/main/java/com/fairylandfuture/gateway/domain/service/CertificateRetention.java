package com.fairylandfuture.gateway.domain.service;

import lombok.AllArgsConstructor;

import java.time.Duration;
import java.time.Instant;

/**
 * 域名移除后,它的证书保留多久。
 */
@AllArgsConstructor
public class CertificateRetention {

    private final Duration period;

    /**
     * 在这个时间之前移除的已经过期,不能再使用。
     */
    public Instant cutoff() {
        return Instant.now().minus(period);
    }
}
