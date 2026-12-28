package com.fairylandfuture.gateway.common.enums;

/**
 * 某一层对一个插件的选择。
 */
public enum PluginMode {
    /**
     * 本层没有设置,使用上级的配置。不保存记录,只出现在查询结果和预览里。
     */
    INHERIT,
    /**
     * 本层的完整配置,替换上级的配置,不合并字段。
     */
    OVERRIDE,
    /**
     * 本层不启用,不再向上查找。全局不能禁用。
     */
    DISABLED
}
