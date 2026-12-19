package com.fairylandfuture.gateway.common.enums;

/**
 * 插件配置所在的层级。规则继承站点,站点继承全局,规则之间没有继承关系。
 */
public enum PluginScope {
    /**
     * 这套网关的全部业务站点,不包括管理域名和证书验证。
     */
    GLOBAL,
    SITE,
    RULE
}
