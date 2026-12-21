package com.fairylandfuture.gateway.interfaces.rest.payload.plugin;

import com.fairylandfuture.gateway.application.contract.result.plugin.PluginDefinitionResult.FieldResult;
import com.fairylandfuture.gateway.application.contract.result.plugin.PluginDefinitionResult;
import com.fairylandfuture.gateway.common.enums.PluginFieldType;
import com.fairylandfuture.gateway.common.enums.PluginScope;
import com.fairylandfuture.gateway.common.enums.SiteRuleType;
import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.util.List;

/**
 * 插件及其表单定义。
 */
@Getter
@AllArgsConstructor
public class PluginDefinitionResponse {

    @Schema(description = "插件名,也是接口路径里的名称", example = "rate-limiting")
    private final String name;
    @Schema(description = "显示名称")
    private final String title;
    @Schema(description = "说明")
    private final String description;
    @Schema(description = "当前用户可以设置的层级")
    private final List<PluginScope> scopes;
    @Schema(description = "适用的规则类型。不适用的规则不受上级设置影响,也不能直接设置")
    private final List<SiteRuleType> ruleTypes;
    @Schema(description = "配置的字段,按它生成表单")
    private final List<FieldResponse> fields;

    public static PluginDefinitionResponse of(PluginDefinitionResult result) {
        return new PluginDefinitionResponse(result.getName(), result.getTitle(), result.getDescription(),
                result.getScopes(), result.getRuleTypes(), result.getFields().stream().map(FieldResponse::of).toList());
    }

    /**
     * 不适用于该类型的项不返回。
     */
    @Getter
    @AllArgsConstructor
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class FieldResponse {

        @Schema(description = "字段名")
        private final String name;
        @Schema(description = "类型")
        private final PluginFieldType type;
        @Schema(description = "说明")
        private final String description;
        @Schema(description = "OVERRIDE 时是否必须填写")
        private final boolean required;
        @Schema(description = "填写表单时的默认值,不会自动启用插件")
        private final Object defaultValue;
        @Schema(description = "整数的最小值")
        private final Long minimum;
        @Schema(description = "整数的最大值")
        private final Long maximum;
        @Schema(description = "列表最多的项数")
        private final Integer maxItems;
        @Schema(description = "ENUM 和 ENUM_LIST 可以选择的值")
        private final List<String> options;

        static FieldResponse of(FieldResult field) {
            return new FieldResponse(field.getName(), field.getType(), field.getDescription(), field.isRequired(),
                    field.getDefaultValue(), field.getMinimum(), field.getMaximum(), field.getMaxItems(),
                    field.getOptions().isEmpty() ? null : field.getOptions());
        }
    }
}
