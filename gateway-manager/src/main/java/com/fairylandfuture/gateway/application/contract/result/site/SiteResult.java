package com.fairylandfuture.gateway.application.contract.result.site;

import com.fairylandfuture.gateway.application.contract.shared.RateLimitSetting;
import com.fairylandfuture.gateway.common.enums.SiteRuleType;
import com.fairylandfuture.gateway.domain.model.plugin.PluginConfigDomain;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.IpRestrictionConfig;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.KeyAuthConfig;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.PluginSnapshot;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.PluginTarget;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.RateLimit;
import com.fairylandfuture.gateway.domain.model.site.SiteDomain;
import com.fairylandfuture.gateway.domain.model.site.valueobject.DomainName;
import com.fairylandfuture.gateway.domain.model.site.valueobject.SiteRule;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * 站点。owner 是所有者的用户名,currentRelease 在没有发布过时为 null。
 * ipAllow、ipDeny、requireKey、rateLimit 是 0.2.x 的字段,只表示本层的覆盖,不是最终生效的结果:
 * 继承来的和禁用的都显示为空。原样提交回来也不会把继承变成覆盖。最终结果见插件接口。
 */
@Getter
@AllArgsConstructor
public class SiteResult {

    private final long id;
    private final String name;
    private final String owner;
    private final List<String> domains;
    private final boolean forceHttps;
    private final List<String> ipAllow;
    private final List<String> ipDeny;
    private final List<RuleResult> rules;
    private final Integer currentRelease;
    private final String externalRef;
    private final Instant createdAt;
    private final Instant updatedAt;

    /**
     * plugins 是这个站点和它的规则上的插件设置,可以包含其他站点的,会被忽略。
     */
    public static SiteResult of(SiteDomain site, Collection<PluginConfigDomain> plugins) {
        PluginSnapshot snapshot = PluginSnapshot.of(plugins);
        Optional<IpRestrictionConfig> ip = override(snapshot, PluginTarget.site(site.getId()), IpRestrictionConfig.NAME)
                .map(IpRestrictionConfig.class::cast);
        return new SiteResult(site.getId(), site.getName(), site.getOwnerName(),
                site.getDomains().stream().map(DomainName::getValue).toList(), site.isForceHttps(),
                ip.map(IpRestrictionConfig::allowOrEmpty).orElse(List.of()),
                ip.map(IpRestrictionConfig::denyOrEmpty).orElse(List.of()),
                site.getRules().stream().map(rule -> RuleResult.of(site.getId(), rule, snapshot)).toList(),
                site.getCurrentRelease(), site.getExternalRef(), site.getCreatedAt(), site.getUpdatedAt());
    }

    private static Optional<Object> override(PluginSnapshot snapshot, PluginTarget target, String plugin) {
        return snapshot.find(target, plugin).filter(PluginConfigDomain::isOverride).map(PluginConfigDomain::getConfig);
    }

    /**
     * 不适用于该类型的字段为 null。没有限流覆盖时 rateLimit 为 null,没有设置读超时时 readTimeout 为 null。
     */
    @Getter
    @AllArgsConstructor
    public static class RuleResult {

        private final long ruleId;
        private final String path;
        private final SiteRuleType type;
        private final String upstream;
        private final Boolean websocket;
        private final Boolean spaFallback;
        private final Boolean requireKey;
        private final RateLimitSetting rateLimit;
        private final Integer readTimeout;
        private final Boolean stripPrefix;

        private static RuleResult of(long siteId, SiteRule rule, PluginSnapshot snapshot) {
            boolean proxy = rule.getType() == SiteRuleType.PROXY;
            PluginTarget target = PluginTarget.rule(siteId, rule.getId());
            RateLimit limit = (RateLimit) override(snapshot, target, RateLimit.NAME).orElse(null);
            return new RuleResult(rule.getId(), rule.getPath().getValue(), rule.getType(), rule.getUpstreamName(),
                    proxy ? rule.isWebsocket() : null, proxy ? null : rule.isSpaFallback(),
                    proxy ? override(snapshot, target, KeyAuthConfig.NAME).isPresent() : null,
                    limit == null ? null : new RateLimitSetting(limit.getSecond(), limit.getMinute(), limit.getHour()),
                    rule.getReadTimeout(), proxy ? null : rule.isStripPrefix());
        }
    }
}
