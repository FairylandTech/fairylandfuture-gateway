package com.fairylandfuture.gateway.application.service;

import com.fairylandfuture.gateway.application.contract.command.PluginCommand;
import com.fairylandfuture.gateway.application.contract.shared.CurrentUser;
import com.fairylandfuture.gateway.common.enums.ErrorCode;
import com.fairylandfuture.gateway.common.enums.PluginMode;
import com.fairylandfuture.gateway.common.enums.PluginScope;
import com.fairylandfuture.gateway.common.enums.SiteRuleType;
import com.fairylandfuture.gateway.common.exception.DomainException;
import com.fairylandfuture.gateway.domain.model.plugin.PluginConfigDomain;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.PluginCatalog;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.PluginConfig;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.PluginDefinition;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.PluginTarget;
import com.fairylandfuture.gateway.domain.model.site.valueobject.SiteRule;
import com.fairylandfuture.gateway.domain.repository.PluginRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * 校验并保存插件设置。站点接口和插件接口共用,都在 ConfigPublisher.change 里、取得锁之后调用。
 */
@Component
@RequiredArgsConstructor
class PluginSettings {

    private final PluginRepository plugins;

    /**
     * 插件定义声明的权限:全局只有管理员能设置,站点和规则看插件是否允许所有者设置。
     */
    static void checkEditable(CurrentUser caller, PluginDefinition definition, PluginScope scope) {
        if (!definition.editableBy(caller.isAdmin(), scope)) {
            throw DomainException.forbidden(scope == PluginScope.GLOBAL
                    ? "只有管理员可以设置全局的插件" : "只有管理员可以设置插件 " + definition.getName());
        }
    }

    /**
     * 检查权限,再校验内容。ruleType 是规则的类型,不是规则时为 null。
     */
    static PluginConfigDomain configure(CurrentUser caller, PluginDefinition definition, PluginTarget target,
                                        SiteRuleType ruleType, PluginCommand command) {
        checkEditable(caller, definition, target.getScope());
        return PluginConfigDomain.configure(definition, target, ruleType, command.getMode(), command.getConfig(),
                command.isEnforced());
    }

    /**
     * 新建站点或新增规则时一起提交的插件。只接受 OVERRIDE 和 DISABLED,没有列出的插件继承上级。
     */
    void saveInitial(CurrentUser caller, PluginTarget target, SiteRuleType ruleType,
                     Map<String, PluginCommand> initial) {
        if (initial == null) {
            return;
        }
        initial.forEach((name, command) -> {
            PluginDefinition definition = PluginCatalog.find(name).orElseThrow(() -> DomainException.invalid(
                    ErrorCode.VALIDATION_FAILED, "initialPlugins 里的插件不存在:" + name, Map.of("plugin", name)));
            if (command == null) {
                throw DomainException.invalid(ErrorCode.VALIDATION_FAILED, "initialPlugins 里的 " + name + " 不能为 null",
                        Map.of("plugin", name));
            }
            plugins.save(configure(caller, definition, target, ruleType, command));
        });
    }

    /**
     * 0.2.x 的访问控制字段只表示本层的覆盖:有值时保存为覆盖;没有值时删除本层的覆盖,已有的禁用保持不变。
     */
    void replaceLegacy(PluginTarget target, String pluginName, PluginConfig config) {
        if (config != null) {
            plugins.save(PluginConfigDomain.builder().pluginName(pluginName).target(target)
                    .mode(PluginMode.OVERRIDE).config(config).build());
        } else if (plugins.find(target, pluginName).filter(PluginConfigDomain::isOverride).isPresent()) {
            plugins.delete(target, pluginName);
        }
    }

    /**
     * 规则改了类型后,本层的插件必须仍然适用,例如 key-auth 只适用于 PROXY。
     */
    void checkApplicable(long siteId, SiteRule rule) {
        PluginTarget target = PluginTarget.rule(siteId, rule.getId());
        plugins.findBySite(siteId).stream().filter(config -> config.getTarget().equals(target))
                .filter(config -> !PluginCatalog.get(config.getPluginName()).appliesTo(rule.getType()))
                .findFirst().ifPresent(config -> {
                    throw DomainException.conflict(ErrorCode.CONFLICT, "规则 " + rule.getId() + " 改为 " + rule.getType()
                                    + " 后,它的插件 " + config.getPluginName() + " 不再适用,请先删除规则上的这项设置",
                            Map.of("ruleId", rule.getId(), "plugin", config.getPluginName()));
                });
    }
}
