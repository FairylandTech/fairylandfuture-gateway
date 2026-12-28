package com.fairylandfuture.gateway.domain.model.user;

import com.fairylandfuture.gateway.common.enums.UserRole;
import com.fairylandfuture.gateway.common.exception.DomainException;
import lombok.Builder;
import lombok.Getter;

import java.time.Instant;

/**
 * 用户,聚合根。
 */
@Getter
@Builder
public class UserDomain {

    /**
     * 内置管理员。使用 .env 里的密钥,不能停用或降级,避免所有人都无法登录。
     */
    public static final long BUILT_IN_ID = 1;

    /**
     * 保存之前为 null。
     */
    private final Long id;
    private final String name;
    private final Instant createdAt;
    private final Instant updatedAt;
    private UserRole role;
    private boolean enabled;

    public static UserDomain create(String name, UserRole role) {
        return UserDomain.builder().name(name).role(role).enabled(true).build();
    }

    public void modify(UserRole role, boolean enabled) {
        if (isBuiltIn() && (role != UserRole.ADMIN || !enabled)) {
            throw DomainException.conflict("内置管理员不能停用或降级");
        }
        this.role = role;
        this.enabled = enabled;
    }

    public void checkRemovable() {
        if (isBuiltIn()) {
            throw DomainException.conflict("内置管理员不能删除");
        }
    }

    private boolean isBuiltIn() {
        return id != null && id == BUILT_IN_ID;
    }
}
