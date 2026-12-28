package com.fairylandfuture.gateway.domain.model.plugin;

import com.fairylandfuture.gateway.common.enums.ErrorCode;
import com.fairylandfuture.gateway.common.enums.PluginMode;
import com.fairylandfuture.gateway.common.enums.PluginScope;
import com.fairylandfuture.gateway.common.enums.SiteRuleType;
import com.fairylandfuture.gateway.common.exception.DomainException;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.PluginConfig;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.PluginDefinition;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.PluginTarget;
import lombok.Builder;
import lombok.Getter;

import java.time.Instant;
import java.util.Map;
import java.util.Objects;

/**
 * 某一层对一个插件的显式设置。只保存用户填写的内容,不把上级的值复制下来;没有记录表示继承。
 */
@Getter
@Builder
public class PluginConfigDomain {

    /**
     * 保存之前为 null。
     */
    private final Long id;
    private final String pluginName;
    private final PluginTarget target;
    /**
     * OVERRIDE 或 DISABLED。
     */
    private final PluginMode mode;
    /**
     * DISABLED 时为 null。
     */
    private final PluginConfig config;
    /**
     * 强制下级使用这份配置,只有全局可以设置。
     */
    private final boolean enforced;
    private final Instant createdAt;
    private final Instant updatedAt;

    /**
     * 校验并创建一条设置。ruleType 是规则的类型,不是规则时为 null。权限由调用方检查。
     */
    public static PluginConfigDomain configure(PluginDefinition definition, PluginTarget target, SiteRuleType ruleType,
                                               PluginMode mode, Map<String, ?> config, boolean enforced) {
        String plugin = definition.getName();
        PluginScope scope = target.getScope();
        if (!definition.allows(scope)) {
            throw invalid(plugin, null, "插件 " + plugin + " 不能设置在" + name(scope) + "上");
        }
        if (mode == null || mode == PluginMode.INHERIT) {
            throw invalid(plugin, "mode", "mode 只能是 OVERRIDE 或 DISABLED。恢复继承请删除本层的设置");
        }
        if (scope == PluginScope.GLOBAL && mode == PluginMode.DISABLED) {
            throw invalid(plugin, "mode", "全局只能设置 OVERRIDE,取消默认值请删除全局的设置");
        }
        if (enforced && scope != PluginScope.GLOBAL) {
            throw invalid(plugin, "enforced", "只有全局的设置可以强制");
        }
        if (scope == PluginScope.RULE && !definition.appliesTo(ruleType)) {
            throw invalid(plugin, null, "插件 " + plugin + " 不适用于 " + ruleType + " 规则");
        }
        if (mode == PluginMode.DISABLED) {
            if (config != null) {
                throw invalid(plugin, "config", "DISABLED 不能填写 config");
            }
            return PluginConfigDomain.builder().pluginName(plugin).target(target).mode(mode).build();
        }
        if (config == null) {
            throw invalid(plugin, "config", "OVERRIDE 必须填写 config");
        }
        return PluginConfigDomain.builder().pluginName(plugin).target(target).mode(mode)
                .config(definition.parse(scope, config)).enforced(enforced).build();
    }

    private static String name(PluginScope scope) {
        return switch (scope) {
            case GLOBAL -> "全局";
            case SITE -> "站点";
            case RULE -> "规则";
        };
    }

    private static DomainException invalid(String plugin, String field, String message) {
        return DomainException.invalid(ErrorCode.VALIDATION_FAILED, message,
                field == null ? Map.of("plugin", plugin) : Map.of("plugin", plugin, "field", field));
    }

    public boolean isOverride() {
        return mode == PluginMode.OVERRIDE;
    }

    /**
     * 两条设置的内容是否相同,不比较编号和时间。
     */
    public boolean hasSameSetting(PluginConfigDomain other) {
        return pluginName.equals(other.pluginName) && target.equals(other.target) && mode == other.mode
                && enforced == other.enforced
                && Objects.equals(config == null ? null : config.toMap(),
                other.config == null ? null : other.config.toMap());
    }
}
