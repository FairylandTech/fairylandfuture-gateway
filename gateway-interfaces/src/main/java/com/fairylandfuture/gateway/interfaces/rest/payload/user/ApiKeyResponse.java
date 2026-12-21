package com.fairylandfuture.gateway.interfaces.rest.payload.user;

import com.fairylandfuture.gateway.application.contract.result.user.ApiKeyResult;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.time.Instant;

/**
 * API Key 的信息。prefix 是密钥的开头几位,只用来辨认。
 */
@Getter
@AllArgsConstructor
public class ApiKeyResponse {

    @Schema(description = "编号")
    private final long id;
    @Schema(description = "名称")
    private final String name;
    @Schema(description = "密钥的开头几位,只用来辨认")
    private final String prefix;
    @Schema(description = "创建时间")
    private final Instant createdAt;
    @Schema(description = "过期时间,不过期时为 null")
    private final Instant expiresAt;
    @Schema(description = "最近使用的时间,每分钟最多更新一次,没有使用过时为 null")
    private final Instant lastUsedAt;

    public static ApiKeyResponse of(ApiKeyResult key) {
        return new ApiKeyResponse(key.getId(), key.getName(), key.getPrefix(), key.getCreatedAt(),
                key.getExpiresAt(), key.getLastUsedAt());
    }
}
