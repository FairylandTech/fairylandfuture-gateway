package com.fairylandfuture.gateway.application.contract.shared;

import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * 每秒、每分钟、每小时最多的请求数,为 null 的不限制。
 */
@Getter
@AllArgsConstructor
public class RateLimitSetting {

    private final Integer second;
    private final Integer minute;
    private final Integer hour;
}
