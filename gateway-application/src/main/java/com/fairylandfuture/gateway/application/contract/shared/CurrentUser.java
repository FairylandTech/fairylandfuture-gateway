package com.fairylandfuture.gateway.application.contract.shared;

import com.fairylandfuture.gateway.common.enums.UserRole;
import com.fairylandfuture.gateway.domain.model.user.valueobject.Caller;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.time.Instant;

/**
 * 当前请求的调用方。
 */
@Getter
@AllArgsConstructor
public class CurrentUser {

    private final long userId;
    private final String name;
    private final UserRole role;
    /**
     * 所用 API Key 的过期时间,不过期时为 null。
     */
    private final Instant keyExpiresAt;

    public static CurrentUser of(Caller caller) {
        return new CurrentUser(
                caller.getUserId(), caller.getName(), caller.getRole(), caller.getKeyExpiresAt());
    }

    public Caller toDomain() {
        return new Caller(userId, name, role, keyExpiresAt);
    }

    public boolean isAdmin() {
        return role == UserRole.ADMIN;
    }
}
