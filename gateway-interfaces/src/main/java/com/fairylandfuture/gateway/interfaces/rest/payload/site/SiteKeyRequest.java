package com.fairylandfuture.gateway.interfaces.rest.payload.site;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;

/**
 * 创建站点的访问密钥。
 */
@Getter
@Setter
public class SiteKeyRequest {

    @NotBlank
    @Size(max = 100)
    @Schema(description = "名称,用来区分调用方", example = "手机客户端")
    private String name;
}
