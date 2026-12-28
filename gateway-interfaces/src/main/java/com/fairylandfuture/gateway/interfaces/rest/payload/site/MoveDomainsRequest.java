package com.fairylandfuture.gateway.interfaces.rest.payload.site;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;

import java.util.List;

/**
 * 把域名移到另一个站点。
 */
@Getter
@Setter
public class MoveDomainsRequest {

    @NotNull
    @Schema(description = "目标站点的编号。普通用户只能填写自己的站点", example = "2")
    private Long targetSiteId;
    @NotEmpty
    @Size(max = 1000)
    @Schema(description = "要移动的域名,单次最多 1000 个", example = "[\"a.example.com\"]")
    private List<String> domains;
}
