package com.fairylandfuture.gateway.interfaces.rest.payload.plugin;

import com.fairylandfuture.gateway.application.contract.result.plugin.EffectivePluginsResult;
import com.fairylandfuture.gateway.common.enums.RateLimitBy;
import com.fairylandfuture.gateway.common.enums.SiteRuleType;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.util.List;

/**
 * 一条规则按数据库里的设置最终生效的插件,不代表 Kong 的实时状态。
 */
@Getter
@AllArgsConstructor
public class EffectivePluginsResponse {

    @Schema(description = "站点编号")
    private final long siteId;
    @Schema(description = "规则编号")
    private final long ruleId;
    @Schema(description = "规则的路径")
    private final String path;
    @Schema(description = "规则的类型")
    private final SiteRuleType type;
    @Schema(description = "适用于这条规则的全部插件")
    private final List<EffectivePluginResponse> plugins;
    @Schema(description = "限流按什么计数:KEY 按访问密钥,IP 按访客 IP。不限流时为 null")
    private final RateLimitBy rateLimitBy;
    @Schema(description = "域名有证书、强制 HTTPS 时,用 HTTP 访问得到的状态码:需要访问密钥时 426,否则 308。"
            + "站点不强制 HTTPS 时为 null")
    private final Integer httpRedirectStatus;

    public static EffectivePluginsResponse of(EffectivePluginsResult result) {
        return new EffectivePluginsResponse(result.getSiteId(), result.getRuleId(), result.getPath(), result.getType(),
                result.getPlugins().stream().map(EffectivePluginResponse::of).toList(), result.getRateLimitBy(),
                result.getHttpRedirectStatus());
    }
}
