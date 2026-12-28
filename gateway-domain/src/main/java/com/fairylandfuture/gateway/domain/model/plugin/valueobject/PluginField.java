package com.fairylandfuture.gateway.domain.model.plugin.valueobject;

import com.fairylandfuture.gateway.common.enums.PluginFieldType;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.util.List;

/**
 * 插件配置的一个字段,用于生成管理页面的表单。实际的校验由配置值对象完成。
 */
@Getter
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public final class PluginField {

    private final String name;
    private final PluginFieldType type;
    private final String description;
    private final boolean required;
    /**
     * 只用于填写表单,不会自动启用插件。没有时为 null。
     */
    private final Object defaultValue;
    /**
     * 整数的范围,其他类型为 null。
     */
    private final Long minimum;
    private final Long maximum;
    /**
     * 列表最多的项数,其他类型为 null。
     */
    private final Integer maxItems;
    /**
     * ENUM 和 ENUM_LIST 可以选择的值,其他类型为空。
     */
    private final List<String> options;

    static PluginField integer(String name, String description, boolean required, long minimum, long maximum,
                               Object defaultValue) {
        return new PluginField(name, PluginFieldType.INTEGER, description, required, defaultValue, minimum, maximum,
                null, List.of());
    }

    static PluginField bool(String name, String description, Object defaultValue) {
        return new PluginField(name, PluginFieldType.BOOLEAN, description, false, defaultValue, null, null, null,
                List.of());
    }

    static PluginField choice(String name, String description, List<String> options, Object defaultValue) {
        return new PluginField(name, PluginFieldType.ENUM, description, false, defaultValue, null, null, null, options);
    }

    static PluginField strings(String name, String description, boolean required, int maxItems) {
        return new PluginField(name, PluginFieldType.STRING_LIST, description, required, null, null, null, maxItems,
                List.of());
    }

    static PluginField choices(String name, String description, List<String> options, Object defaultValue) {
        return new PluginField(name, PluginFieldType.ENUM_LIST, description, false, defaultValue, null, null,
                options.size(), options);
    }
}
