package com.fairylandfuture.gateway.application.service;

import com.fairylandfuture.gateway.application.contract.command.PluginCommand;
import com.fairylandfuture.gateway.application.contract.result.plugin.EffectivePluginResult;
import com.fairylandfuture.gateway.application.contract.result.plugin.EffectivePluginsResult;
import com.fairylandfuture.gateway.application.contract.result.plugin.PluginConfigResult;
import com.fairylandfuture.gateway.application.contract.result.plugin.PluginDefinitionResult;
import com.fairylandfuture.gateway.application.contract.result.plugin.PluginPreviewResult.PluginChange;
import com.fairylandfuture.gateway.application.contract.result.plugin.PluginPreviewResult.RuleChange;
import com.fairylandfuture.gateway.application.contract.result.plugin.PluginPreviewResult;
import com.fairylandfuture.gateway.application.contract.shared.CurrentUser;
import com.fairylandfuture.gateway.application.contract.shared.PluginLocation;
import com.fairylandfuture.gateway.application.port.AuditNotes;
import com.fairylandfuture.gateway.application.publish.ConfigPublisher;
import com.fairylandfuture.gateway.common.enums.ChangeImpact;
import com.fairylandfuture.gateway.common.enums.PluginMode;
import com.fairylandfuture.gateway.common.enums.PluginScope;
import com.fairylandfuture.gateway.common.enums.SiteRuleType;
import com.fairylandfuture.gateway.common.exception.DomainException;
import com.fairylandfuture.gateway.domain.model.plugin.PluginConfigDomain;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.EffectivePlugin;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.IpRestrictionConfig;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.PluginCatalog;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.PluginDefinition;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.PluginSnapshot;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.PluginTarget;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.RulePlugins;
import com.fairylandfuture.gateway.domain.model.site.SiteDomain;
import com.fairylandfuture.gateway.domain.model.site.valueobject.SiteRule;
import com.fairylandfuture.gateway.domain.repository.PluginRepository;
import com.fairylandfuture.gateway.domain.repository.SiteRepository;
import com.fairylandfuture.gateway.domain.service.PluginChangePolicy;
import com.fairylandfuture.gateway.domain.service.PluginResolver;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;

import static java.util.stream.Collectors.toMap;

/**
 * 插件的目录、各层的设置、生效结果和变更预览。
 * 站点的所有者由 AccessInterceptor 先检查一次,这里在锁里或只读快照里再核对站点所有者和规则归属。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PluginServiceApplication {

    private final PluginRepository plugins;
    private final SiteRepository sites;
    private final ConfigPublisher publisher;
    private final PluginResolver resolver;
    private final PluginChangePolicy changes;
    private final AuditNotes audit;

    private static PluginDefinition definition(String name) {
        return PluginCatalog.find(name).orElseThrow(() -> DomainException.notFound("插件不存在:" + name));
    }

    private static String describe(PluginMode mode, boolean enforced) {
        return switch (mode) {
            case OVERRIDE -> enforced ? "设置为强制覆盖" : "设置为覆盖";
            case DISABLED -> "设置为禁用";
            case INHERIT -> "恢复继承";
        };
    }

    public List<PluginDefinitionResult> catalog(CurrentUser caller) {
        return PluginCatalog.all().stream().map(definition -> PluginDefinitionResult.of(definition, caller.isAdmin()))
                .toList();
    }

    public PluginDefinitionResult schema(CurrentUser caller, String name) {
        return PluginDefinitionResult.of(definition(name), caller.isAdmin());
    }

    /**
     * 本层的显式设置,标出被全局强制覆盖的。
     */
    public List<PluginConfigResult> list(CurrentUser caller, PluginLocation location) {
        PluginTarget target = location.toTarget();
        locate(caller, target);
        List<PluginConfigDomain> records = target.getScope() == PluginScope.GLOBAL
                ? plugins.findGlobal() : plugins.findBySite(target.getSiteId());
        Map<String, Boolean> enforced = globalEnforced();
        return PluginSnapshot.of(records).findAll(target).stream().map(config -> result(config, enforced)).toList();
    }

    /**
     * 完整替换本层的一条设置。与原来的设置相同时不重新下发。
     */
    public PluginConfigResult put(CurrentUser caller, PluginLocation location, String name, PluginCommand command) {
        PluginTarget target = location.toTarget();
        PluginDefinition definition = definition(name);
        Saved saved = publisher.change(() -> {
            Located located = locate(caller, target);
            PluginConfigDomain config = PluginSettings.configure(caller, definition, target, located.ruleType(), command);
            boolean changed = plugins.find(target, name).map(existing -> !existing.hasSameSetting(config)).orElse(true);
            if (changed) {
                plugins.save(config);
            }
            audit.note("插件 " + name + ":" + target.describe() + describe(config.getMode(), config.isEnforced()));
            return new Saved(plugins.find(target, name).orElseThrow(), changed);
        }, result -> result.changed);
        log.info("插件 {}:{}{}{}", name, target.describe(), describe(command.getMode(), command.isEnforced()),
                saved.changed ? "" : ",没有变化");
        return result(saved.config, globalEnforced());
    }

    /**
     * 删除本层的设置,恢复继承;全局表示取消默认值。没有设置时不重新下发。
     */
    public void delete(CurrentUser caller, PluginLocation location, String name) {
        PluginTarget target = location.toTarget();
        PluginDefinition definition = definition(name);
        boolean deleted = publisher.change(() -> {
            locate(caller, target);
            PluginSettings.checkEditable(caller, definition, target.getScope());
            audit.note("插件 " + name + ":" + target.describe() + "恢复继承");
            return plugins.delete(target, name);
        }, removed -> removed);
        if (deleted) {
            log.info("插件 {}:{}恢复继承", name, target.describe());
        }
    }

    /**
     * 按数据库里的设置计算的最终结果,不代表 Kong 的实时状态。普通用户看不到全局黑名单的地址。
     */
    public EffectivePluginsResult effective(CurrentUser caller, long siteId, long ruleId) {
        Located located = locate(caller, PluginTarget.rule(siteId, ruleId));
        RulePlugins resolved = resolver.resolve(siteSnapshot(siteId), siteId, located.rule);
        return EffectivePluginsResult.of(located.site, located.rule, resolved, caller.isAdmin());
    }

    /**
     * 预览覆盖、禁用或恢复继承(mode 为 INHERIT)对各条规则的影响,不保存,不下发,不加锁。保存时会在锁里重新校验。
     */
    public PluginPreviewResult preview(CurrentUser caller, PluginLocation location, String name,
                                       PluginCommand command) {
        PluginTarget target = location.toTarget();
        PluginDefinition definition = definition(name);
        Located located = locate(caller, target);
        UnaryOperator<PluginSnapshot> change;
        if (command.getMode() == PluginMode.INHERIT) {
            PluginSettings.checkEditable(caller, definition, target.getScope());
            if (command.getConfig() != null || command.isEnforced()) {
                throw DomainException.invalid("INHERIT 表示删除本层的设置,不能填写 config 和 enforced");
            }
            change = snapshot -> snapshot.without(target, name);
        } else {
            PluginConfigDomain config = PluginSettings.configure(caller, definition, target, located.ruleType(), command);
            change = snapshot -> snapshot.with(config);
        }
        boolean global = target.getScope() == PluginScope.GLOBAL;
        PluginSnapshot before = global ? PluginSnapshot.of(plugins.findAll()) : siteSnapshot(target.getSiteId());
        PluginSnapshot after = change.apply(before);
        List<SiteDomain> affected = global ? sites.findAll() : List.of(located.site);

        List<RuleChange> ruleChanges = new ArrayList<>();
        for (SiteDomain site : affected) {
            for (SiteRule rule : site.getRules()) {
                if (target.getRuleId() == null || target.getRuleId().equals(rule.getId())) {
                    compare(site, rule, resolver.resolve(before, site.getId(), rule),
                            resolver.resolve(after, site.getId(), rule), caller.isAdmin(), ruleChanges);
                }
            }
        }
        // 完整的配置也要能下发,例如大小不超过上限
        publisher.check(global ? after : change.apply(PluginSnapshot.of(plugins.findAll())));

        List<RuleChange> sorted = new ArrayList<>(ruleChanges);
        sorted.sort(Comparator.comparingInt(rule -> rule.isRelaxed() ? 0 : rule.isReview() ? 1 : 2));
        return new PluginPreviewResult(
                (int) ruleChanges.stream().mapToLong(RuleChange::getSiteId).distinct().count(), ruleChanges.size(),
                (int) ruleChanges.stream().filter(RuleChange::isRelaxed).count(),
                (int) ruleChanges.stream().filter(RuleChange::isReview).count(),
                sorted.size() > PluginPreviewResult.MAX_CHANGES,
                sorted.stream().limit(PluginPreviewResult.MAX_CHANGES).toList());
    }

    private void compare(SiteDomain site, SiteRule rule, RulePlugins before, RulePlugins after, boolean admin,
                         List<RuleChange> ruleChanges) {
        List<PluginChange> pluginChanges = new ArrayList<>();
        for (EffectivePlugin previous : before.getPlugins()) {
            EffectivePlugin next = after.find(previous.getName()).orElseThrow();
            ChangeImpact impact = changes.compare(previous, next);
            if (impact != null) {
                pluginChanges.add(new PluginChange(previous.getName(), impact, EffectivePluginResult.of(previous, admin),
                        EffectivePluginResult.of(next, admin)));
            }
        }
        if (pluginChanges.isEmpty()) {
            return;
        }
        ruleChanges.add(new RuleChange(site.getId(), site.getName(), rule.getId(), rule.getPath().getValue(),
                pluginChanges.stream().anyMatch(change -> change.getImpact() == ChangeImpact.RELAXED),
                pluginChanges.stream().anyMatch(change -> change.getImpact() == ChangeImpact.REVIEW),
                pluginChanges, EffectivePluginsResult.rateLimitBy(before), EffectivePluginsResult.rateLimitBy(after),
                EffectivePluginsResult.httpRedirectStatus(site, before),
                EffectivePluginsResult.httpRedirectStatus(site, after)));
    }

    private PluginSnapshot siteSnapshot(long siteId) {
        return PluginSnapshot.of(Stream.concat(plugins.findGlobal().stream(), plugins.findBySite(siteId).stream())
                .toList());
    }

    private Map<String, Boolean> globalEnforced() {
        return plugins.findGlobal().stream().collect(toMap(PluginConfigDomain::getPluginName,
                PluginConfigDomain::isEnforced));
    }

    private static PluginConfigResult result(PluginConfigDomain config, Map<String, Boolean> globalEnforced) {
        return PluginConfigResult.of(config, globalEnforced.getOrDefault(config.getPluginName(), false),
                IpRestrictionConfig.NAME.equals(config.getPluginName()));
    }

    /**
     * 全局只有管理员能访问。站点不存在或不是自己的返回 SITE_NOT_FOUND,规则不属于这个站点返回 NOT_FOUND。
     */
    private Located locate(CurrentUser caller, PluginTarget target) {
        if (target.getScope() == PluginScope.GLOBAL) {
            if (!caller.isAdmin()) {
                throw DomainException.forbidden("需要管理员权限");
            }
            return new Located(null, null);
        }
        SiteDomain site = sites.findById(target.getSiteId())
                .filter(found -> caller.isAdmin() || found.isOwnedBy(caller.getUserId()))
                .orElseThrow(() -> DomainException.siteNotFound(target.getSiteId()));
        SiteRule rule = target.getRuleId() == null ? null : site.findRule(target.getRuleId())
                .orElseThrow(() -> DomainException.notFound("规则不存在或不属于该站点:" + target.getRuleId()));
        return new Located(site, rule);
    }

    /**
     * 设置所在的站点和规则,全局时都为 null。
     */
    private static final class Located {

        private final SiteDomain site;
        private final SiteRule rule;

        private Located(SiteDomain site, SiteRule rule) {
            this.site = site;
            this.rule = rule;
        }

        private SiteRuleType ruleType() {
            return rule == null ? null : rule.getType();
        }
    }

    private static final class Saved {

        private final PluginConfigDomain config;
        private final boolean changed;

        private Saved(PluginConfigDomain config, boolean changed) {
            this.config = config;
            this.changed = changed;
        }
    }
}
