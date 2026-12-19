package com.fairylandfuture.gateway.application.contract.result;

import com.fairylandfuture.gateway.application.contract.shared.RateLimitSetting;
import com.fairylandfuture.gateway.common.enums.SiteRuleType;
import com.fairylandfuture.gateway.domain.model.site.SiteDomain;
import com.fairylandfuture.gateway.domain.model.site.valueobject.DomainName;
import com.fairylandfuture.gateway.domain.model.site.valueobject.RateLimit;
import com.fairylandfuture.gateway.domain.model.site.valueobject.SiteRule;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.time.Instant;
import java.util.List;

/**
 * 站点。owner 是所有者的用户名,currentRelease 在没有发布过时为 null。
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

    public static SiteResult of(SiteDomain site) {
        return new SiteResult(site.getId(), site.getName(), site.getOwnerName(),
                site.getDomains().stream().map(DomainName::getValue).toList(), site.isForceHttps(),
                site.getIpAccess().getAllow(), site.getIpAccess().getDeny(),
                site.getRules().stream().map(RuleResult::of).toList(), site.getCurrentRelease(),
                site.getExternalRef(),
                site.getCreatedAt(), site.getUpdatedAt());
    }

    /**
     * 不适用于该类型的字段为 null。不限流时 rateLimit 为 null,没有设置读超时时 readTimeout 为 null。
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

        private static RuleResult of(SiteRule rule) {
            boolean proxy = rule.getType() == SiteRuleType.PROXY;
            return new RuleResult(rule.getId(), rule.getPath().getValue(), rule.getType(), rule.getUpstreamName(),
                    proxy ? rule.isWebsocket() : null, proxy ? null : rule.isSpaFallback(),
                    proxy ? rule.isRequireKey() : null, toSetting(rule.getRateLimit()), rule.getReadTimeout(),
                    proxy ? null : rule.isStripPrefix());
        }

        private static RateLimitSetting toSetting(RateLimit limit) {
            return limit == null ? null
                    : new RateLimitSetting(limit.getSecond(), limit.getMinute(), limit.getHour());
        }
    }
}
