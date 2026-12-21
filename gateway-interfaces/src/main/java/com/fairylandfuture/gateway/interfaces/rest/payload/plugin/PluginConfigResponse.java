package com.fairylandfuture.gateway.interfaces.rest.payload.plugin;

import com.fairylandfuture.gateway.application.contract.result.plugin.PluginConfigResult;
import com.fairylandfuture.gateway.common.enums.PluginMode;
import com.fairylandfuture.gateway.common.enums.PluginScope;
import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.time.Instant;
import java.util.Map;

/**
 * 一层的一条插件设置。为 null 的字段不返回。
 */
@Getter
@AllArgsConstructor
@JsonInclude(JsonInclude.Include.NON_NULL)
public class PluginConfigResponse {

    @Schema(description = "插件名")
    private final String name;
    @Schema(description = "层级")
    private final PluginScope scope;
    @Schema(description = "站点编号,全局时不返回")
    private final Long siteId;
    @Schema(description = "规则编号,只用于规则")
    private final Long ruleId;
    @Schema(description = "OVERRIDE 或 DISABLED")
    private final PluginMode mode;
    @Schema(description = "是否强制下级使用,只有全局可能为 true")
    private final boolean enforced;
    @Schema(description = "本层填写的配置,DISABLED 时不返回")
    private final Map<String, Object> config;
    @Schema(description = "是否被全局强制的设置覆盖、暂时不起作用。解除强制后恢复")
    private final boolean overriddenByEnforced;
    @Schema(description = "只用于 ip-restriction:全局黑名单是否强制。强制时,本层禁用也不能去掉全局黑名单")
    private final Boolean globalDenyEnforced;
    @Schema(description = "修改时间")
    private final Instant updatedAt;

    public static PluginConfigResponse of(PluginConfigResult result) {
        return new PluginConfigResponse(result.getName(), result.getScope(), result.getSiteId(), result.getRuleId(),
                result.getMode(), result.isEnforced(), result.getConfig(), result.isOverriddenByEnforced(),
                result.getGlobalDenyEnforced(), result.getUpdatedAt());
    }
}
