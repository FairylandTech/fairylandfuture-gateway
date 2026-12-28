package com.fairylandfuture.gateway.domain.service;

import com.fairylandfuture.gateway.domain.model.certificate.valueobject.RenewalWindow;

import java.security.cert.X509Certificate;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * 什么时候续期,以及失败后等待多久。
 */
public final class RenewalPolicy {

    /**
     * 多久向证书机构查询一次建议的续期时间。
     */
    public static final Duration CHECK_INTERVAL = Duration.ofHours(12);
    /**
     * 域名还没有解析到本网关时,多久重新检查一次。
     */
    public static final Duration DNS_CHECK_INTERVAL = Duration.ofMinutes(5);
    /**
     * 连续失败后的等待时间。Let's Encrypt 限制同一域名每小时最多 5 次验证失败。
     */
    private static final List<Duration> BACKOFF = List.of(
            Duration.ofMinutes(15), Duration.ofHours(1), Duration.ofHours(6), Duration.ofHours(24));
    /**
     * 两次尝试之间至少间隔多久。
     */
    public static final Duration MIN_RETRY_INTERVAL = BACKOFF.getFirst();

    private RenewalPolicy() {
    }

    public static Duration backoff(int previousFailures) {
        return BACKOFF.get(Math.min(previousFailures, BACKOFF.size() - 1));
    }

    /**
     * 优先采用证书机构建议的时间,否则在剩余三分之一有效期时续期。
     */
    public static Instant firstRenewal(String domain, X509Certificate leaf, Optional<RenewalWindow> suggested) {
        Instant renewAt = suggested.map(window -> window.pointFor(domain)).orElseGet(() -> {
            Instant start = leaf.getNotBefore().toInstant();
            Instant end = leaf.getNotAfter().toInstant();
            return end.minus(Duration.between(start, end).dividedBy(3));
        });
        // 即使证书机构建议立即续期,也不连续重签,避免耗尽签发额度
        Instant earliest = Instant.now().plus(CHECK_INTERVAL);
        return renewAt.isBefore(earliest) ? earliest : renewAt;
    }
}
