package com.fairylandfuture.gateway.application.contract.command;

import com.fairylandfuture.gateway.common.enums.PluginMode;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.util.Map;

/**
 * 设置一层的一个插件。预览时 mode 可以是 INHERIT,表示删除本层的设置。
 */
@Getter
@AllArgsConstructor
public class PluginCommand {

    private final PluginMode mode;
    /**
     * 插件的配置,DISABLED 和 INHERIT 时为 null。显式的 null 字段原样保留,由插件拒绝。
     */
    private final Map<String, Object> config;
    /**
     * 只用于全局,没有传时为 null。
     */
    private final Boolean enforced;

    public boolean isEnforced() {
        return Boolean.TRUE.equals(enforced);
    }
}
