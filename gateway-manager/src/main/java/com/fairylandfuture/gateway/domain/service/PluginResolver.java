package com.fairylandfuture.gateway.domain.service;

import com.fairylandfuture.gateway.common.enums.ErrorCode;
import com.fairylandfuture.gateway.common.enums.PluginMode;
import com.fairylandfuture.gateway.common.enums.PluginScope;
import com.fairylandfuture.gateway.common.enums.PluginSource;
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

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

/**
 * 计算每条规则最终生效的插件。发布、启动和定时校准、查询和预览都用它,同样的设置得到同样的结果。
 * <p>
 * 每个插件单独计算,规则之间没有继承关系:/api/orders 不继承 /api,两条规则都直接继承站点。
 * <ol>
 *     <li>插件不适用于规则的类型时,上级的设置不参与计算。</li>
 *     <li>ip-restriction 的两个名单分别计算,见 {@link #resolveIp}。</li>
 *     <li>其他插件有全局强制的设置时直接使用它,下级的设置暂时不起作用。</li>
 *     <li>否则按规则、站点、全局的顺序找第一条设置,禁用的设置也算。都没有时不启用。</li>
 * </ol>
 */
public class PluginResolver {

    /**
     * 合并后的 IP 黑名单最多的项数:全局、站点、规则各 200 项。
     */
    public static final int MAX_MERGED_DENY = 3 * IpRestrictionConfig.MAX_ITEMS;

    /**
     * 全部站点的规则,按规则编号索引。
     */
    public Map<Long, RulePlugins> resolveAll(PluginSnapshot snapshot, List<SiteDomain> sites) {
        Map<Long, RulePlugins> result = new HashMap<>();
        for (SiteDomain site : sites) {
            for (SiteRule rule : site.getRules()) {
                result.put(rule.getId(), resolve(snapshot, site.getId(), rule));
            }
        }
        return result;
    }

    public RulePlugins resolve(PluginSnapshot snapshot, long siteId, SiteRule rule) {
        PluginTarget ruleTarget = PluginTarget.rule(siteId, rule.getId());
        PluginTarget siteTarget = PluginTarget.site(siteId);
        List<EffectivePlugin> plugins = new ArrayList<>();
        for (PluginDefinition definition : PluginCatalog.all()) {
            if (!definition.appliesTo(rule.getType())) {
                continue;
            }
            String name = definition.getName();
            Optional<PluginConfigDomain> ruleConfig = find(snapshot, definition, ruleTarget);
            Optional<PluginConfigDomain> siteConfig = find(snapshot, definition, siteTarget);
            Optional<PluginConfigDomain> globalConfig = find(snapshot, definition, PluginTarget.global());
            PluginMode mode = ruleConfig.map(PluginConfigDomain::getMode).orElse(PluginMode.INHERIT);
            plugins.add(name.equals(IpRestrictionConfig.NAME)
                    ? resolveIp(rule, mode, ruleConfig, siteConfig, globalConfig)
                    : resolveWhole(name, mode, ruleConfig, siteConfig, globalConfig));
        }
        return new RulePlugins(plugins);
    }

    private static Optional<PluginConfigDomain> find(PluginSnapshot snapshot, PluginDefinition definition,
                                                     PluginTarget target) {
        return definition.allows(target.getScope())
                ? snapshot.find(target, definition.getName()) : Optional.empty();
    }

    /**
     * 整份覆盖的插件:不合并字段。
     */
    private static EffectivePlugin resolveWhole(String name, PluginMode mode, Optional<PluginConfigDomain> ruleConfig,
                                                Optional<PluginConfigDomain> siteConfig,
                                                Optional<PluginConfigDomain> globalConfig) {
        EffectivePlugin.EffectivePluginBuilder plugin = EffectivePlugin.builder().name(name).mode(mode);
        Optional<PluginConfigDomain> enforced = globalConfig.filter(PluginConfigDomain::isEnforced);
        if (enforced.isPresent()) {
            return plugin.enabled(true).source(PluginSource.GLOBAL).enforced(true)
                    .config(enforced.get().getConfig()).build();
        }
        return Stream.of(ruleConfig, siteConfig, globalConfig).flatMap(Optional::stream).findFirst()
                .map(config -> plugin.enabled(config.isOverride()).source(config.getTarget().toSource())
                        .config(config.isOverride() ? config.getConfig() : null).build())
                .orElseGet(() -> plugin.enabled(false).source(PluginSource.NONE).build());
    }

    /**
     * IP 黑白名单分别计算,站点的白名单和全局的黑名单可以同时生效。
     * <ul>
     *     <li>allow 从规则向站点找第一条填写了 allow 的覆盖。遇到禁用,或都没有填写时,没有白名单。</li>
     *     <li>deny 从规则向上累加,遇到禁用时停止。按全局、站点、规则的顺序合并,重复的地址只保留第一次出现的。</li>
     *     <li>全局黑名单强制时,即使遇到禁用也保留它。</li>
     * </ul>
     */
    private static EffectivePlugin resolveIp(SiteRule rule, PluginMode mode, Optional<PluginConfigDomain> ruleConfig,
                                             Optional<PluginConfigDomain> siteConfig,
                                             Optional<PluginConfigDomain> globalConfig) {
        List<String> allow = List.of();
        PluginSource allowSource = PluginSource.NONE;
        for (PluginConfigDomain config : Stream.of(ruleConfig, siteConfig).flatMap(Optional::stream).toList()) {
            if (!config.isOverride()) {
                allowSource = config.getTarget().toSource();
                break;
            }
            IpRestrictionConfig ip = (IpRestrictionConfig) config.getConfig();
            if (ip.hasAllow()) {
                allow = ip.getAllow();
                allowSource = config.getTarget().toSource();
                break;
            }
        }

        boolean enforced = globalConfig.filter(PluginConfigDomain::isEnforced).isPresent();
        List<PluginConfigDomain> contributing = new ArrayList<>();
        boolean stopped = false;
        for (PluginConfigDomain config : Stream.of(ruleConfig, siteConfig, globalConfig)
                .flatMap(Optional::stream).toList()) {
            if (!config.isOverride()) {
                stopped = true;
                break;
            }
            contributing.add(config);
        }
        if (stopped && enforced) {
            contributing.add(globalConfig.get());
        }
        Set<String> merged = new LinkedHashSet<>();
        Set<String> local = new LinkedHashSet<>();
        List<String> globalDeny = List.of();
        List<PluginSource> denySources = new ArrayList<>();
        for (PluginConfigDomain config : contributing.reversed()) {
            List<String> deny = ((IpRestrictionConfig) config.getConfig()).denyOrEmpty();
            if (deny.isEmpty()) {
                continue;
            }
            denySources.add(config.getTarget().toSource());
            merged.addAll(deny);
            if (config.getTarget().getScope() == PluginScope.GLOBAL) {
                globalDeny = deny;
            } else {
                local.addAll(deny);
            }
        }
        if (merged.size() > MAX_MERGED_DENY) {
            throw DomainException.invalid(ErrorCode.VALIDATION_FAILED,
                    "规则 " + rule.getPath() + " 合并后的 IP 黑名单超过 " + MAX_MERGED_DENY + " 项",
                    Map.of("plugin", IpRestrictionConfig.NAME, "field", "deny", "ruleId", rule.getId()));
        }
        boolean enabled = !allow.isEmpty() || !merged.isEmpty();
        return EffectivePlugin.builder().name(IpRestrictionConfig.NAME).mode(mode).enabled(enabled)
                .enforced(enforced)
                .config(enabled ? IpRestrictionConfig.merged(allow, List.copyOf(merged)) : null)
                .allowSource(allowSource).denySources(List.copyOf(denySources))
                .globalDeny(globalDeny).localDeny(List.copyOf(local)).build();
    }
}
