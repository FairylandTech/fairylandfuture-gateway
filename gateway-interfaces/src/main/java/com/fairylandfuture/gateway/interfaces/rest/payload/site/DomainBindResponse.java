package com.fairylandfuture.gateway.interfaces.rest.payload.site;

import com.fairylandfuture.gateway.application.contract.result.site.DomainBindResult;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.util.Locale;

/**
 * 批量增加域名时,其中一个域名的结果。
 */
@Getter
@AllArgsConstructor
public class DomainBindResponse {

    @Schema(description = "请求里填写的内容")
    private final String input;
    @Schema(description = "规范化后的域名(小写,国际化域名为 punycode)。格式不正确时为 null")
    private final String domain;
    @Schema(description = "added 已增加,exists 已在本站点,conflict 不能使用(被其他站点占用或保留给管理 API),invalid 格式不正确",
            allowableValues = {"added", "exists", "conflict", "invalid"})
    private final String status;
    @Schema(description = "没有增加的原因,status 为 added 时为 null")
    private final String message;

    public static DomainBindResponse of(DomainBindResult result) {
        return new DomainBindResponse(result.getInput(), result.getDomain(),
                result.getStatus().name().toLowerCase(Locale.ROOT), result.getMessage());
    }
}
