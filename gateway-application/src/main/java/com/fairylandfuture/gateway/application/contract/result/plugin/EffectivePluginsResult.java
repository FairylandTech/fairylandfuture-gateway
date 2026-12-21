package com.fairylandfuture.gateway.application.contract.result.plugin;

import com.fairylandfuture.gateway.common.enums.RateLimitBy;
import com.fairylandfuture.gateway.common.enums.SiteRuleType;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.RulePlugins;
import com.fairylandfuture.gateway.domain.model.site.SiteDomain;
import com.fairylandfuture.gateway.domain.model.site.valueobject.SiteRule;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.util.List;

/**
 * 一条规则按数据库里的设置最终生效的插件,不代表 Kong 的实时状态。
 */
@Getter
@AllArgsConstructor
public class EffectivePluginsResult {

    private final long siteId;
    private final long ruleId;
    private final String path;
    private final SiteRuleType type;
    private final List<EffectivePluginResult> plugins;
    /**
     * 不限流时为 null。
     */
    private final RateLimitBy rateLimitBy;
    /**
     * 域名有证书、强制 HTTPS 时,用 HTTP 访问得到的状态码:需要访问密钥时 426,否则 308。站点不强制 HTTPS 时为 null。
     */
    private final Integer httpRedirectStatus;

    public static EffectivePluginsResult of(SiteDomain site, SiteRule rule, RulePlugins plugins, boolean admin) {
        return new EffectivePluginsResult(site.getId(), rule.getId(), rule.getPath().getValue(), rule.getType(),
                plugins.getPlugins().stream().map(plugin -> EffectivePluginResult.of(plugin, admin)).toList(),
                rateLimitBy(plugins), httpRedirectStatus(site, plugins));
    }

    public static RateLimitBy rateLimitBy(RulePlugins plugins) {
        return plugins.rateLimit() == null ? null : plugins.requiresKey() ? RateLimitBy.KEY : RateLimitBy.IP;
    }

    public static Integer httpRedirectStatus(SiteDomain site, RulePlugins plugins) {
        return site.isForceHttps() ? plugins.requiresKey() ? 426 : 308 : null;
    }
}
