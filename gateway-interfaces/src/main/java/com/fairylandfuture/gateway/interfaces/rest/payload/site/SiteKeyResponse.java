package com.fairylandfuture.gateway.interfaces.rest.payload.site;

import com.fairylandfuture.gateway.application.contract.result.site.SiteKeyResult;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.time.Instant;

/**
 * 站点访问密钥的信息。prefix 是密钥的开头几位,只用来辨认。
 */
@Getter
@AllArgsConstructor
public class SiteKeyResponse {

    @Schema(description = "编号")
    private final long id;
    @Schema(description = "名称")
    private final String name;
    @Schema(description = "密钥的开头几位,只用来辨认")
    private final String prefix;
    @Schema(description = "创建时间")
    private final Instant createdAt;

    public static SiteKeyResponse of(SiteKeyResult key) {
        return new SiteKeyResponse(key.getId(), key.getName(), key.getPrefix(), key.getCreatedAt());
    }
}
