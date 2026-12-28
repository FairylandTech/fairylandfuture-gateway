package com.fairylandfuture.gateway.domain.model.plugin.valueobject;

import com.fairylandfuture.gateway.common.enums.PluginMode;
import com.fairylandfuture.gateway.common.enums.PluginSource;
import lombok.Builder;
import lombok.Getter;

import java.util.List;
import java.util.Objects;

/**
 * 一个插件对一条规则最终生效的结果。由 PluginResolver 计算,不保存。
 */
@Getter
@Builder
public final class EffectivePlugin {

    private final String name;
    /**
     * 规则自己的选择,没有设置时为 INHERIT。
     */
    private final PluginMode mode;
    private final boolean enabled;
    /**
     * 生效的配置来自哪一层。ip-restriction 的两个名单分别记录,这里为 null。
     */
    private final PluginSource source;
    /**
     * 是否被全局强制。ip-restriction 表示全局黑名单是否强制。
     */
    private final boolean enforced;
    /**
     * 生效的配置,没有启用时为 null。ip-restriction 是合并后的两个名单。
     */
    private final PluginConfig config;
    /**
     * ip-restriction:决定白名单的层级,包括显式清空或禁用所在的层级。
     */
    private final PluginSource allowSource;
    /**
     * ip-restriction:参与合并并且提供了地址的层级,按合并的顺序。
     */
    private final List<PluginSource> denySources;
    /**
     * ip-restriction:参与合并的全局黑名单。普通用户只能看到它的条数。
     */
    private final List<String> globalDeny;
    /**
     * ip-restriction:参与合并的站点和规则的黑名单,已去重。
     */
    private final List<String> localDeny;

    public boolean isIpRestriction() {
        return IpRestrictionConfig.NAME.equals(name);
    }

    /**
     * 对访客的效果是否相同:是否启用和生效的配置。
     */
    public boolean hasSameEffect(EffectivePlugin other) {
        return enabled == other.enabled && Objects.equals(config == null ? null : config.toMap(),
                other.config == null ? null : other.config.toMap());
    }
}
