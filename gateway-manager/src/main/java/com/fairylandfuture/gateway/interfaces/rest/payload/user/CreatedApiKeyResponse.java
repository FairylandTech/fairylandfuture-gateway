package com.fairylandfuture.gateway.interfaces.rest.payload.user;

import com.fairylandfuture.gateway.application.contract.result.user.CreatedApiKey;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.time.Instant;

/**
 * 刚创建的 API Key。key 是完整的密钥,只返回这一次。
 */
@Getter
@AllArgsConstructor
public class CreatedApiKeyResponse {

    @Schema(description = "编号")
    private final long id;
    @Schema(description = "名称")
    private final String name;
    @Schema(description = "完整的密钥,只在创建时返回这一次")
    private final String key;
    @Schema(description = "过期时间,不过期时为 null")
    private final Instant expiresAt;

    public static CreatedApiKeyResponse of(CreatedApiKey key) {
        return new CreatedApiKeyResponse(key.getId(), key.getName(), key.getKey(), key.getExpiresAt());
    }
}
