package com.fairylandfuture.gateway.application.contract.result.plugin;

import com.fairylandfuture.gateway.common.enums.PluginMode;
import com.fairylandfuture.gateway.common.enums.PluginScope;
import com.fairylandfuture.gateway.domain.model.plugin.PluginConfigDomain;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.time.Instant;
import java.util.Map;

/**
 * 一层的一条插件设置。
 */
@Getter
@AllArgsConstructor
public class PluginConfigResult {

    private final String name;
    private final PluginScope scope;
    private final Long siteId;
    private final Long ruleId;
    private final PluginMode mode;
    private final boolean enforced;
    /**
     * DISABLED 时为 null。
     */
    private final Map<String, Object> config;
    /**
     * 是否被全局强制的设置覆盖、暂时不起作用。解除强制后恢复。
     */
    private final boolean overriddenByEnforced;
    /**
     * 只用于 ip-restriction:全局黑名单是否强制。强制时,本层禁用也不能去掉全局黑名单。其他插件为 null。
     */
    private final Boolean globalDenyEnforced;
    private final Instant updatedAt;

    /**
     * globalEnforced 表示同名插件的全局设置是否强制。
     */
    public static PluginConfigResult of(PluginConfigDomain config, boolean globalEnforced, boolean ipRestriction) {
        boolean lower = config.getTarget().getScope() != PluginScope.GLOBAL;
        return new PluginConfigResult(config.getPluginName(), config.getTarget().getScope(),
                config.getTarget().getSiteId(), config.getTarget().getRuleId(), config.getMode(), config.isEnforced(),
                config.getConfig() == null ? null : config.getConfig().toMap(),
                lower && globalEnforced && !ipRestriction, ipRestriction ? globalEnforced : null,
                config.getUpdatedAt());
    }
}
