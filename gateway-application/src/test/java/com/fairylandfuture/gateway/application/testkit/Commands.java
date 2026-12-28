package com.fairylandfuture.gateway.application.testkit;

import com.fairylandfuture.gateway.application.contract.command.PluginCommand;
import com.fairylandfuture.gateway.application.contract.command.SiteCommand;
import com.fairylandfuture.gateway.application.contract.command.SiteCommand.RuleCommand;
import com.fairylandfuture.gateway.application.contract.shared.RateLimitSetting;
import com.fairylandfuture.gateway.common.enums.PluginMode;
import com.fairylandfuture.gateway.common.enums.SiteRuleType;

import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * 命令对象的简写。返回的是 builder,其他字段可以接着设置:
 * <pre>{@code
 * site("a.example.com", proxy("/a", "web").ruleId(1L), staticFiles("/docs/")).name("文档").build()
 * }</pre>
 */
public final class Commands {

    private Commands() {
    }

    /**
     * 名称是“测试站点”,forceHttps 为 true,与接口层没有传 forceHttps 时相同。多个域名用 domains(...) 覆盖。
     */
    public static SiteCommand.SiteCommandBuilder site(String domain, RuleCommand.RuleCommandBuilder... rules) {
        return SiteCommand.builder().name("测试站点").domains(List.of(domain)).forceHttps(true)
                .rules(Stream.of(rules).map(RuleCommand.RuleCommandBuilder::build).toList());
    }

    public static RuleCommand.RuleCommandBuilder proxy(String path, String upstream) {
        return RuleCommand.builder().path(path).type(SiteRuleType.PROXY).upstream(upstream);
    }

    public static RuleCommand.RuleCommandBuilder staticFiles(String path) {
        return RuleCommand.builder().path(path).type(SiteRuleType.STATIC);
    }

    public static RateLimitSetting rateLimit(Integer second, Integer minute, Integer hour) {
        return new RateLimitSetting(second, minute, hour);
    }

    public static PluginCommand override(Map<String, Object> config) {
        return new PluginCommand(PluginMode.OVERRIDE, config, null);
    }

    /**
     * 全局的强制覆盖。
     */
    public static PluginCommand enforced(Map<String, Object> config) {
        return new PluginCommand(PluginMode.OVERRIDE, config, true);
    }

    public static PluginCommand disabled() {
        return new PluginCommand(PluginMode.DISABLED, null, null);
    }

    /**
     * 只用于预览:删除本层的设置。
     */
    public static PluginCommand inherit() {
        return new PluginCommand(PluginMode.INHERIT, null, null);
    }
}
