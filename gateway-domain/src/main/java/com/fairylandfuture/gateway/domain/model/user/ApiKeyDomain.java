package com.fairylandfuture.gateway.domain.model.user;

import com.fairylandfuture.gateway.common.exception.DomainException;
import com.fairylandfuture.gateway.domain.model.user.valueobject.ApiKeySecret;
import com.fairylandfuture.gateway.domain.model.user.valueobject.Caller;
import lombok.Builder;
import lombok.Getter;

import java.time.Instant;

/**
 * API Key 的信息。prefix 是密钥的开头几位,只用来辨认。完整的密钥不保存。
 */
@Getter
@Builder
public class ApiKeyDomain {

    /**
     * 保存之前为 null。
     */
    private final Long id;
    private final long userId;
    private final String name;
    private final String prefix;
    private final Instant expiresAt;
    private final Instant lastUsedAt;
    private final boolean enabled;
    private final Instant createdAt;
    private final Instant updatedAt;

    /**
     * 由 caller 为 userId 创建一个密钥。expiresAt 为 null 表示不过期。
     */
    public static ApiKeyDomain create(Caller caller, long userId, String name, ApiKeySecret secret, Instant expiresAt) {
        if (expiresAt != null && !expiresAt.isAfter(Instant.now())) {
            throw DomainException.invalid("过期时间必须晚于现在");
        }
        // 否则临时密钥泄露后,可以用它创建一个长期有效的密钥
        Instant limit = caller.getKeyExpiresAt();
        if (limit != null && (expiresAt == null || expiresAt.isAfter(limit))) {
            throw DomainException.invalid("新密钥的过期时间不能晚于当前使用的密钥:" + limit);
        }
        return ApiKeyDomain.builder().userId(userId).name(name).prefix(secret.prefix()).expiresAt(expiresAt)
                .enabled(true).build();
    }

    /**
     * 用于操作日志。
     */
    public String describe() {
        return "API Key " + name + "(" + prefix + "…)";
    }
}
