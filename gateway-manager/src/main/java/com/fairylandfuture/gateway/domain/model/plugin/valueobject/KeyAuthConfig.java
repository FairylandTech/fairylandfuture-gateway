package com.fairylandfuture.gateway.domain.model.plugin.valueobject;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 访问时必须带上站点的访问密钥。没有可以设置的字段:请求头、是否隐藏密钥等都由网关固定。
 */
public final class KeyAuthConfig implements PluginConfig {

    public static final String NAME = "key-auth";
    public static final KeyAuthConfig INSTANCE = new KeyAuthConfig();

    private KeyAuthConfig() {
    }

    public static KeyAuthConfig parse(Map<String, ?> input) {
        new ConfigReader(NAME, input);
        return INSTANCE;
    }

    @Override
    public Map<String, Object> toMap() {
        return new LinkedHashMap<>();
    }
}
