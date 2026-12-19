package com.fairylandfuture.gateway.domain.model.plugin.valueobject;

import com.fairylandfuture.gateway.common.enums.PluginScope;
import com.fairylandfuture.gateway.common.enums.SiteRuleType;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.Getter;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;

/**
 * 一个可以使用的插件。定义写在代码里,随 manager 的版本发布,不保存在数据库。
 */
@Getter
@Builder(access = AccessLevel.PACKAGE)
public final class PluginDefinition {

    /**
     * 业务名称,也是接口路径里的名称。
     */
    private final String name;
    private final String title;
    private final String description;
    /**
     * 可以设置的层级。
     */
    private final Set<PluginScope> scopes;
    /**
     * 适用的规则类型。不适用的规则不受上级配置影响,也不能直接设置。
     */
    private final Set<SiteRuleType> ruleTypes;
    private final List<PluginField> fields;
    /**
     * 站点所有者能否在自己的站点和规则上设置。为 false 时只有管理员能设置。全局只有管理员能设置。
     */
    private final boolean ownerEditable;
    @Getter(AccessLevel.NONE)
    private final BiFunction<PluginScope, Map<String, ?>, PluginConfig> parser;

    public boolean allows(PluginScope scope) {
        return scopes.contains(scope);
    }

    public boolean appliesTo(SiteRuleType type) {
        return ruleTypes.contains(type);
    }

    public boolean editableBy(boolean admin, PluginScope scope) {
        return admin || scope != PluginScope.GLOBAL && ownerEditable;
    }

    /**
     * 校验并转换某一层填写的配置。
     */
    public PluginConfig parse(PluginScope scope, Map<String, ?> input) {
        return parser.apply(scope, input);
    }
}
