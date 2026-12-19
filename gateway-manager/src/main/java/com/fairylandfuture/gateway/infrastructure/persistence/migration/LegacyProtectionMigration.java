package com.fairylandfuture.gateway.infrastructure.persistence.migration;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fairylandfuture.gateway.common.enums.IpRuleAction;
import com.fairylandfuture.gateway.common.enums.PluginMode;
import com.fairylandfuture.gateway.common.enums.SiteRuleType;
import com.fairylandfuture.gateway.domain.model.plugin.PluginConfigDomain;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.IpRestrictionConfig;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.KeyAuthConfig;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.PluginConfig;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.PluginTarget;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.RateLimit;
import com.fairylandfuture.gateway.domain.repository.PluginRepository;
import com.fairylandfuture.gateway.infrastructure.persistence.dataobject.site.SiteIpRuleDO;
import com.fairylandfuture.gateway.infrastructure.persistence.dataobject.site.SiteRuleDO;
import com.fairylandfuture.gateway.infrastructure.persistence.mapper.ConstraintMapper;
import com.fairylandfuture.gateway.infrastructure.persistence.mapper.SiteIpRuleMapper;
import com.fairylandfuture.gateway.infrastructure.persistence.mapper.SiteRuleMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static java.util.stream.Collectors.groupingBy;
import static java.util.stream.Collectors.toList;

/**
 * 0.3.0:把 0.2.x 的访问控制转换为插件设置,原来的行为不变。
 * <ul>
 *     <li>站点的 IP 名单 → 站点的 ip-restriction 覆盖,保持原来的顺序,为空的名单不写。</li>
 *     <li>规则的 require_key → 规则的 key-auth 覆盖。</li>
 *     <li>规则的 limit_* → 规则的 rate-limiting 覆盖,只写有值的周期。</li>
 * </ul>
 * 没有任何访问控制的站点和规则不写记录,全局也没有默认值。转换后不再读写原来的列和 site_ip_rules,
 * 它们暂时保留,以后的版本删除。
 */
@Slf4j
@Component
@RequiredArgsConstructor
class LegacyProtectionMigration implements GatewayMigration {

    private final SiteIpRuleMapper ipRules;
    private final SiteRuleMapper rules;
    private final PluginRepository plugins;
    private final ConstraintMapper constraints;

    @Override
    public int version() {
        return 2;
    }

    @Override
    public String description() {
        return "站点的 IP 黑白名单、规则的访问密钥和限流转换为插件设置";
    }

    @Override
    public void apply() {
        int count = 0;
        Map<Long, List<SiteIpRuleDO>> ipRulesBySite = ipRules.selectList(Wrappers.<SiteIpRuleDO>lambdaQuery()
                        .orderByAsc(SiteIpRuleDO::getSiteId, SiteIpRuleDO::getPosition)).stream()
                .collect(groupingBy(SiteIpRuleDO::getSiteId, TreeMap::new, toList()));
        for (Map.Entry<Long, List<SiteIpRuleDO>> site : ipRulesBySite.entrySet()) {
            IpRestrictionConfig config = IpRestrictionConfig.legacy(cidrs(site.getValue(), IpRuleAction.ALLOW),
                    cidrs(site.getValue(), IpRuleAction.DENY));
            if (config != null) {
                count += save(PluginTarget.site(site.getKey()), IpRestrictionConfig.NAME, config);
            }
        }
        for (SiteRuleDO rule : rules.selectList(Wrappers.<SiteRuleDO>lambdaQuery()
                .and(where -> where.eq(SiteRuleDO::getRequireKey, true).or().isNotNull(SiteRuleDO::getLimitSecond)
                        .or().isNotNull(SiteRuleDO::getLimitMinute).or().isNotNull(SiteRuleDO::getLimitHour))
                .orderByAsc(SiteRuleDO::getId))) {
            PluginTarget target = PluginTarget.rule(rule.getSiteId(), rule.getId());
            if (rule.getRequireKey() && rule.getType() == SiteRuleType.PROXY) {
                count += save(target, KeyAuthConfig.NAME, KeyAuthConfig.INSTANCE);
            }
            if (RateLimit.restore(rule.getLimitSecond(), rule.getLimitMinute(), rule.getLimitHour()) != null) {
                count += save(target, RateLimit.NAME,
                        RateLimit.parse(rule.getLimitSecond(), rule.getLimitMinute(), rule.getLimitHour()));
            }
        }
        // 这个约束依赖不再更新的 require_key:留着的话,原来需要密钥的规则删除鉴权后也不能改为 STATIC。
        // 是否适用于规则的类型改由插件的定义检查
        constraints.dropConstraint("site_rules", "site_rules_require_key_check");
        log.info("已把 {} 项访问控制转换为插件设置", count);
    }

    private static List<String> cidrs(List<SiteIpRuleDO> rows, IpRuleAction action) {
        return rows.stream().filter(row -> row.getAction() == action).map(SiteIpRuleDO::getCidr).toList();
    }

    /**
     * 已经有设置时不覆盖。
     */
    private int save(PluginTarget target, String pluginName, PluginConfig config) {
        if (plugins.find(target, pluginName).isPresent()) {
            return 0;
        }
        plugins.save(PluginConfigDomain.builder().pluginName(pluginName).target(target).mode(PluginMode.OVERRIDE)
                .config(config).build());
        return 1;
    }
}
