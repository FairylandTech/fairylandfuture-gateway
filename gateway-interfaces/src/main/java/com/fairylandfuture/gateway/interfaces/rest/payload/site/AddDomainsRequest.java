package com.fairylandfuture.gateway.interfaces.rest.payload.site;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;

import java.util.List;

/**
 * 给站点增加域名。格式不正确的域名不会让整个请求失败,所以这里不检查。
 */
@Getter
@Setter
public class AddDomainsRequest {

    @NotEmpty
    @Size(max = 1000)
    @Schema(description = "要增加的域名,单次最多 1000 个", example = "[\"a.example.com\", \"b.example.com\"]")
    private List<String> domains;
}
