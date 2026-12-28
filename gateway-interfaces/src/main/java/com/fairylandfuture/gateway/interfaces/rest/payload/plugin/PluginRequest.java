package com.fairylandfuture.gateway.interfaces.rest.payload.plugin;

import com.fairylandfuture.gateway.application.contract.command.PluginCommand;
import com.fairylandfuture.gateway.common.enums.PluginMode;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Getter;
import lombok.Setter;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 设置一层的一个插件。也用于新建站点时的 initialPlugins 和变更预览。
 */
@Getter
@Setter
@Schema(example = """
        {
          "mode": "OVERRIDE",
          "config": { "second": 50 }
        }""")
public class PluginRequest {

    @NotNull
    @Schema(description = "OVERRIDE 用 config 替换上级的配置;DISABLED 不启用,也不再向上查找,全局不能禁用。"
            + "预览时可以传 INHERIT,模拟删除本层的设置")
    private PluginMode mode;
    @Schema(description = "插件的配置,字段见 /api/v1/plugins/{name}/schema。只用于 OVERRIDE,不合并上级的字段。"
            + "不认识的字段和显式的 null 会被拒绝", example = "{\"second\": 50}")
    private Map<String, Object> config;
    @Schema(description = "是否强制下级使用这份配置,只有管理员可以在全局上设置。强制的 ip-restriction 只强制全局黑名单")
    private Boolean enforced;

    public PluginCommand toCommand() {
        return new PluginCommand(mode, config, enforced);
    }

    public static Map<String, PluginCommand> toCommands(Map<String, PluginRequest> requests) {
        if (requests == null) {
            return null;
        }
        Map<String, PluginCommand> commands = new LinkedHashMap<>();
        requests.forEach((name, request) -> commands.put(name, request == null ? null : request.toCommand()));
        return commands;
    }
}
