package com.fairylandfuture.gateway.common.enums;

/**
 * 插件配置字段的类型,管理页面按它生成表单。
 */
public enum PluginFieldType {
    INTEGER,
    BOOLEAN,
    /**
     * 只能是 options 里的一个值。
     */
    ENUM,
    STRING_LIST,
    /**
     * 每一项只能是 options 里的值。
     */
    ENUM_LIST
}
