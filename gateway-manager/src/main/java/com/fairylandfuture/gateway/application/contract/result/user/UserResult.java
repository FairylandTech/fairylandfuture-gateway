package com.fairylandfuture.gateway.application.contract.result.user;

import com.fairylandfuture.gateway.common.enums.UserRole;
import com.fairylandfuture.gateway.domain.model.user.UserDomain;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.time.Instant;

/**
 * 用户。
 */
@Getter
@AllArgsConstructor
public class UserResult {

    private final long id;
    private final String name;
    private final UserRole role;
    private final boolean enabled;
    private final Instant createdAt;

    public static UserResult of(UserDomain user) {
        return new UserResult(
                user.getId(), user.getName(), user.getRole(), user.isEnabled(), user.getCreatedAt());
    }
}
