package com.fairylandfuture.gateway.domain.model.certificate.valueobject;

import lombok.AllArgsConstructor;

import java.time.Duration;
import java.time.Instant;

/**
 * 证书机构建议的续期时间段。
 */
@AllArgsConstructor
public class RenewalWindow {

    private final Instant start;
    private final Instant end;

    /**
     * 在时间段内选一个点。由域名决定,每次查询结果相同,不同域名则互相错开。
     */
    public Instant pointFor(String domain) {
        return start.plus(Duration.between(start, end)
                .multipliedBy(Math.floorMod(domain.hashCode(), 1000)).dividedBy(1000));
    }
}
