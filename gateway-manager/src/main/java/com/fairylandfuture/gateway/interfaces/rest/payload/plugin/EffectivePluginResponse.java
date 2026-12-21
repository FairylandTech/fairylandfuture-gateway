package com.fairylandfuture.gateway.interfaces.rest.payload.plugin;

import com.fairylandfuture.gateway.application.contract.result.plugin.EffectivePluginResult;
import com.fairylandfuture.gateway.common.enums.PluginMode;
import com.fairylandfuture.gateway.common.enums.PluginSource;
import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.util.List;
import java.util.Map;

/**
 * 一个插件最终生效的结果。ip-restriction 用 sources、enforcedFields 和 globalDenyCount 说明两个名单,
 * 不返回 source 和 enforced;其他插件不返回这三项。
 */
@Getter
@AllArgsConstructor
@JsonInclude(JsonInclude.Include.NON_NULL)
public class EffectivePluginResponse {

    @Schema(description = "插件名")
    private final String name;
    @Schema(description = "规则自己的选择,没有设置时为 INHERIT")
    private final PluginMode mode;
    @Schema(description = "最终是否启用")
    private final boolean enabled;
    @Schema(description = "生效的配置来自哪一层,各层都没有设置时为 NONE")
    private final PluginSource source;
    @Schema(description = "是否被全局强制")
    private final Boolean enforced;
    @Schema(description = "生效的配置,没有启用时不返回。普通用户看到的 ip-restriction 不包括全局黑名单的地址")
    private final Map<String, Object> config;
    @Schema(description = "只用于 ip-restriction:两个名单分别来自哪些层级")
    private final IpSources sources;
    @Schema(description = "只用于 ip-restriction:全局黑名单强制时为 [\"deny\"],否则为空")
    private final List<String> enforcedFields;
    @Schema(description = "只用于 ip-restriction:参与计算的全局黑名单条数")
    private final Integer globalDenyCount;

    public static EffectivePluginResponse of(EffectivePluginResult result) {
        return new EffectivePluginResponse(result.getName(), result.getMode(), result.isEnabled(), result.getSource(),
                result.getEnforced(), result.getConfig(),
                result.getAllowSource() == null ? null : new IpSources(result.getAllowSource(), result.getDenySources()),
                result.getEnforcedFields(), result.getGlobalDenyCount());
    }

    @Getter
    @AllArgsConstructor
    public static class IpSources {

        @Schema(description = "决定白名单的层级,包括显式清空或禁用所在的层级。没有设置时为 NONE")
        private final PluginSource allow;
        @Schema(description = "参与合并并且提供了地址的层级,按合并的顺序")
        private final List<PluginSource> deny;
    }
}
