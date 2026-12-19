package com.fairylandfuture.gateway.domain.model.proxy.valueobject;

import com.fairylandfuture.gateway.domain.model.certificate.valueobject.IssuedCertificate;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.RulePlugins;
import com.fairylandfuture.gateway.domain.model.site.SiteDomain;
import com.fairylandfuture.gateway.domain.model.site.valueobject.AdminHost;
import com.fairylandfuture.gateway.domain.model.site.valueobject.SiteAccessKey;
import com.fairylandfuture.gateway.domain.model.site.valueobject.SiteRule;
import com.fairylandfuture.gateway.domain.model.upstream.UpstreamDomain;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.util.List;
import java.util.Map;

/**
 * 某一时刻的全部业务数据,用来生成完整的代理配置。
 */
@Getter
@AllArgsConstructor
public class ProxyConfiguration {

    private final List<UpstreamDomain> upstreams;
    private final List<SiteDomain> sites;
    /**
     * 每条规则最终生效的插件,按规则编号索引。发布、状态检查和校准用同一份计算结果。
     */
    private final Map<Long, RulePlugins> plugins;
    private final List<SiteAccessKey> accessKeys;
    private final List<IssuedCertificate> certificates;
    private final AdminHost adminDomain;

    /**
     * 没有任何插件,或者规则还没有保存时为 {@link RulePlugins#NONE}。
     */
    public RulePlugins pluginsOf(SiteRule rule) {
        return rule.getId() == null ? RulePlugins.NONE : plugins.getOrDefault(rule.getId(), RulePlugins.NONE);
    }
}
