package com.fairylandfuture.gateway.interfaces.rest.payload.user;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/**
 * 创建 API Key。expiresAt 不传时不过期。
 */
@Getter
@Setter
public class ApiKeyRequest {

    @NotBlank
    @Size(max = 100)
    @Schema(description = "名称,用来区分用途", example = "笔记本电脑")
    private String name;
    @Schema(description = "过期时间,不传时不过期。不能晚于当前使用的密钥", example = "2099-12-31T00:00:00Z")
    private Instant expiresAt;
}
