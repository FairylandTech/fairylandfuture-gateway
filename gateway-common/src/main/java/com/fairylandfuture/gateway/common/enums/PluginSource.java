package com.fairylandfuture.gateway.common.enums;

/**
 * 生效的配置来自哪一层。
 */
public enum PluginSource {
    /**
     * 各层都没有设置。
     */
    NONE,
    GLOBAL,
    SITE,
    RULE
}
