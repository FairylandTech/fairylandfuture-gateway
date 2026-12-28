package com.fairylandfuture.gateway.domain.model.user.valueobject;

import com.fairylandfuture.gateway.common.enums.UserRole;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.time.Instant;

/**
 * 当前请求的调用方。
 */
@Getter
@AllArgsConstructor
public class Caller {

    private final long userId;
    private final String name;
    private final UserRole role;
    /**
     * 所用 API Key 的过期时间,不过期时为 null。
     */
    private final Instant keyExpiresAt;

    public boolean isAdmin() {
        return role == UserRole.ADMIN;
    }
}
