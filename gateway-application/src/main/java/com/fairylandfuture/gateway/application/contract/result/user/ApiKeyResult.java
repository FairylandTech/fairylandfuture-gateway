package com.fairylandfuture.gateway.application.contract.result.user;

import com.fairylandfuture.gateway.domain.model.user.ApiKeyDomain;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.time.Instant;

/**
 * API Key 的信息。prefix 是密钥的开头几位,只用来辨认。
 */
@Getter
@AllArgsConstructor
public class ApiKeyResult {

    private final long id;
    private final String name;
    private final String prefix;
    private final Instant createdAt;
    private final Instant expiresAt;
    private final Instant lastUsedAt;

    public static ApiKeyResult of(ApiKeyDomain key) {
        return new ApiKeyResult(key.getId(), key.getName(), key.getPrefix(), key.getCreatedAt(),
                key.getExpiresAt(), key.getLastUsedAt());
    }
}
