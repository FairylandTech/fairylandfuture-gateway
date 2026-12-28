package com.fairylandfuture.gateway.domain.model.plugin.valueobject;

import java.util.Map;

/**
 * 一个插件在某一层的业务配置。创建时已经校验过字段和取值。
 */
public interface PluginConfig {

    /**
     * 保存和返回给调用方的内容。只包含填写了的字段,按固定的顺序,值只有字符串、整数、布尔值和字符串列表。
     */
    Map<String, Object> toMap();
}
