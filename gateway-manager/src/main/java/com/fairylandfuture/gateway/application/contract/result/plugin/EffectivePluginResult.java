package com.fairylandfuture.gateway.application.contract.result.plugin;

import com.fairylandfuture.gateway.common.enums.PluginMode;
import com.fairylandfuture.gateway.common.enums.PluginSource;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.EffectivePlugin;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.IpRestrictionConfig;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 一个插件对一条规则最终生效的结果。
 * ip-restriction 用 allowSource、denySources、enforcedFields 和 globalDenyCount 说明两个名单,source 和 enforced 为 null;
 * 其他插件这几项为 null。
 */
@Getter
@AllArgsConstructor
public class EffectivePluginResult {

    private final String name;
    private final PluginMode mode;
    private final boolean enabled;
    private final PluginSource source;
    private final Boolean enforced;
    /**
     * 没有启用时为 null。普通用户看到的 ip-restriction 不包括全局黑名单的地址。
     */
    private final Map<String, Object> config;
    private final PluginSource allowSource;
    private final List<PluginSource> denySources;
    private final List<String> enforcedFields;
    private final Integer globalDenyCount;

    /**
     * admin 为 false 时隐藏全局黑名单的地址,只给出条数。
     */
    public static EffectivePluginResult of(EffectivePlugin plugin, boolean admin) {
        if (!plugin.isIpRestriction()) {
            return new EffectivePluginResult(plugin.getName(), plugin.getMode(), plugin.isEnabled(), plugin.getSource(),
                    plugin.isEnforced(), plugin.getConfig() == null ? null : plugin.getConfig().toMap(),
                    null, null, null, null);
        }
        Map<String, Object> config = null;
        if (plugin.isEnabled()) {
            IpRestrictionConfig ip = (IpRestrictionConfig) plugin.getConfig();
            config = new LinkedHashMap<>();
            config.put("allow", ip.allowOrEmpty());
            config.put("deny", admin ? ip.denyOrEmpty() : plugin.getLocalDeny());
        }
        return new EffectivePluginResult(plugin.getName(), plugin.getMode(), plugin.isEnabled(), null, null, config,
                plugin.getAllowSource(), plugin.getDenySources(),
                plugin.isEnforced() ? List.of("deny") : List.of(), plugin.getGlobalDeny().size());
    }
}
