package com.fairylandfuture.gateway.application.contract.result.plugin;

import com.fairylandfuture.gateway.common.enums.PluginFieldType;
import com.fairylandfuture.gateway.common.enums.PluginScope;
import com.fairylandfuture.gateway.common.enums.SiteRuleType;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.PluginDefinition;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.PluginField;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.util.Arrays;
import java.util.List;

/**
 * 可以使用的插件及其表单定义。scopes 只包括当前用户可以设置的层级。
 */
@Getter
@AllArgsConstructor
public class PluginDefinitionResult {

    private final String name;
    private final String title;
    private final String description;
    private final List<PluginScope> scopes;
    private final List<SiteRuleType> ruleTypes;
    private final List<FieldResult> fields;

    public static PluginDefinitionResult of(PluginDefinition definition, boolean admin) {
        return new PluginDefinitionResult(definition.getName(), definition.getTitle(), definition.getDescription(),
                Arrays.stream(PluginScope.values())
                        .filter(scope -> definition.allows(scope) && definition.editableBy(admin, scope)).toList(),
                Arrays.stream(SiteRuleType.values()).filter(definition::appliesTo).toList(),
                definition.getFields().stream().map(FieldResult::of).toList());
    }

    @Getter
    @AllArgsConstructor
    public static class FieldResult {

        private final String name;
        private final PluginFieldType type;
        private final String description;
        private final boolean required;
        private final Object defaultValue;
        private final Long minimum;
        private final Long maximum;
        private final Integer maxItems;
        private final List<String> options;

        private static FieldResult of(PluginField field) {
            return new FieldResult(field.getName(), field.getType(), field.getDescription(), field.isRequired(),
                    field.getDefaultValue(), field.getMinimum(), field.getMaximum(), field.getMaxItems(),
                    field.getOptions());
        }
    }
}
