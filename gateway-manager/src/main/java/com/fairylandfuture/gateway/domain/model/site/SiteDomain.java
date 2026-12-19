package com.fairylandfuture.gateway.domain.model.site;

import com.fairylandfuture.gateway.common.enums.SiteRuleType;
import com.fairylandfuture.gateway.domain.model.site.valueobject.DomainName;
import com.fairylandfuture.gateway.domain.model.site.valueobject.RuleMatches;
import com.fairylandfuture.gateway.domain.model.site.valueobject.RulePath;
import com.fairylandfuture.gateway.domain.model.site.valueobject.SiteRule;
import lombok.Builder;
import lombok.Getter;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * 站点,聚合根。包含绑定的域名和转发规则。IP 黑白名单等插件的设置不在这里,见 PluginConfigDomain。
 */
@Getter
@Builder
public class SiteDomain {

    /**
     * 保存之前为 null。
     */
    private final Long id;
    /**
     * 正在使用的发布版本,没有发布过时为 null。
     */
    private final Integer currentRelease;
    private final boolean enabled;
    private final Instant createdAt;
    private final Instant updatedAt;
    private String name;
    private long ownerId;
    /**
     * 所有者的用户名,只用于显示。
     */
    private String ownerName;
    private List<DomainName> domains;
    private boolean forceHttps;
    private List<SiteRule> rules;
    /**
     * 调用方自己的标识,同一所有者内不重复,没有设置时为 null。
     */
    private String externalRef;

    public static SiteDomain create(String name, long ownerId, List<DomainName> domains, boolean forceHttps,
                                    List<SiteRule> rules, String externalRef) {
        return SiteDomain.builder().name(name).ownerId(ownerId).domains(domains).forceHttps(forceHttps)
                .rules(rules).externalRef(externalRef).enabled(true).build();
    }

    /**
     * 修改规则前,为提交的每条规则找到对应的原有规则,规则见 {@link RuleMatches}。
     * ruleIds 与 paths 一一对应,没有编号的为 null。
     */
    public RuleMatches matchRules(List<Long> ruleIds, List<RulePath> paths) {
        return RuleMatches.match(rules, ruleIds, paths);
    }

    /**
     * rules 里对应原有规则的,编号是原有规则的编号,其他的为 null。没有对应上的原有规则在保存时删除。
     */
    public void modify(String name, long ownerId, List<DomainName> domains, boolean forceHttps,
                       List<SiteRule> rules, String externalRef) {
        this.name = name;
        this.ownerId = ownerId;
        this.domains = domains;
        this.forceHttps = forceHttps;
        this.rules = rules;
        this.externalRef = externalRef;
    }

    /**
     * 本站点编号为 ruleId 的规则。
     */
    public Optional<SiteRule> findRule(long ruleId) {
        return rules.stream().filter(rule -> rule.getId() != null && rule.getId() == ruleId).findFirst();
    }

    public boolean hasStaticRule() {
        return rules.stream().anyMatch(rule -> rule.getType() == SiteRuleType.STATIC);
    }

    public boolean isOwnedBy(long userId) {
        return ownerId == userId;
    }

    public boolean hasDomain(DomainName domain) {
        return domains.contains(domain);
    }

    /**
     * 用于操作日志。
     */
    public String describe() {
        return "站点 " + name + "(" + DomainName.summarize(domains) + "),所有者 " + ownerName;
    }
}
