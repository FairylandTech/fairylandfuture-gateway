package com.fairylandfuture.gateway.interfaces.rest.payload.site;

import com.fairylandfuture.gateway.application.contract.result.site.CreatedSiteKey;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * 刚创建的站点访问密钥。key 是完整的密钥,只返回这一次。
 */
@Getter
@AllArgsConstructor
public class CreatedSiteKeyResponse {

    @Schema(description = "编号")
    private final long id;
    @Schema(description = "名称")
    private final String name;
    @Schema(description = "完整的密钥,只在创建时返回这一次")
    private final String key;

    public static CreatedSiteKeyResponse of(CreatedSiteKey key) {
        return new CreatedSiteKeyResponse(key.getId(), key.getName(), key.getKey());
    }
}
