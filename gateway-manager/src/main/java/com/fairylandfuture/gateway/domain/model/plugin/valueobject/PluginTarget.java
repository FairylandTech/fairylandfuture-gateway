package com.fairylandfuture.gateway.domain.model.plugin.valueobject;

import com.fairylandfuture.gateway.common.enums.PluginScope;
import com.fairylandfuture.gateway.common.enums.PluginSource;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.EqualsAndHashCode;
import lombok.Getter;

/**
 * 插件配置所在的位置:全局、某个站点,或某个站点的某条规则。
 */
@Getter
@EqualsAndHashCode
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public final class PluginTarget {

    private static final PluginTarget GLOBAL = new PluginTarget(PluginScope.GLOBAL, null, null);

    private final PluginScope scope;
    /**
     * 全局时为 null。
     */
    private final Long siteId;
    /**
     * 不是规则时为 null。
     */
    private final Long ruleId;

    public static PluginTarget global() {
        return GLOBAL;
    }

    public static PluginTarget site(long siteId) {
        return new PluginTarget(PluginScope.SITE, siteId, null);
    }

    public static PluginTarget rule(long siteId, long ruleId) {
        return new PluginTarget(PluginScope.RULE, siteId, ruleId);
    }

    public PluginSource toSource() {
        return switch (scope) {
            case GLOBAL -> PluginSource.GLOBAL;
            case SITE -> PluginSource.SITE;
            case RULE -> PluginSource.RULE;
        };
    }

    /**
     * 用于提示和操作日志。
     */
    public String describe() {
        return switch (scope) {
            case GLOBAL -> "全局";
            case SITE -> "站点 " + siteId;
            case RULE -> "站点 " + siteId + " 的规则 " + ruleId;
        };
    }

    String key() {
        return scope + ":" + siteId + ":" + ruleId;
    }

    @Override
    public String toString() {
        return describe();
    }
}
