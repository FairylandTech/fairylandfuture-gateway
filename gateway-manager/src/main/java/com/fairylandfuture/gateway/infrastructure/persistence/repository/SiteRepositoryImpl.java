package com.fairylandfuture.gateway.infrastructure.persistence.repository;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fairylandfuture.gateway.domain.model.search.valueobject.SearchKeyword;
import com.fairylandfuture.gateway.domain.model.site.SiteDomain;
import com.fairylandfuture.gateway.domain.model.site.valueobject.DomainName;
import com.fairylandfuture.gateway.domain.model.site.valueobject.RulePath;
import com.fairylandfuture.gateway.domain.model.site.valueobject.SiteRule;
import com.fairylandfuture.gateway.domain.model.site.valueobject.SiteSearchHit;
import com.fairylandfuture.gateway.domain.repository.SiteRepository;
import com.fairylandfuture.gateway.infrastructure.persistence.dataobject.site.SiteDO;
import com.fairylandfuture.gateway.infrastructure.persistence.dataobject.site.SiteHostDO;
import com.fairylandfuture.gateway.infrastructure.persistence.dataobject.site.SiteRuleDO;
import com.fairylandfuture.gateway.infrastructure.persistence.mapper.SiteHostMapper;
import com.fairylandfuture.gateway.infrastructure.persistence.mapper.SiteMapper;
import com.fairylandfuture.gateway.infrastructure.persistence.mapper.SiteRuleMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import static java.util.stream.Collectors.groupingBy;
import static java.util.stream.Collectors.toMap;

@Repository
@RequiredArgsConstructor
class SiteRepositoryImpl implements SiteRepository {

    private final SiteMapper sites;
    private final SiteHostMapper domains;
    private final SiteRuleMapper rules;

    private static SiteDO toRow(SiteDomain site) {
        SiteDO row = new SiteDO();
        row.setId(site.getId());
        row.setName(site.getName());
        row.setOwnerId(site.getOwnerId());
        row.setForceHttps(site.isForceHttps());
        row.setExternalRef(site.getExternalRef());
        return row;
    }

    private static SiteDomain toDomain(SiteDO row, List<SiteHostDO> domains, List<SiteRuleDO> rules) {
        return SiteDomain.builder()
                .id(row.getId())
                .name(row.getName())
                .ownerId(row.getOwnerId())
                .ownerName(row.getOwnerName())
                .domains(domains.stream().map(domain -> DomainName.restore(domain.getDomain())).toList())
                .forceHttps(row.getForceHttps())
                .rules(rules.stream().map(SiteRepositoryImpl::toDomain).toList())
                .currentRelease(row.getCurrentRelease())
                .externalRef(row.getExternalRef())
                .enabled(row.getEnabled())
                .createdAt(row.getCreatedAt())
                .updatedAt(row.getUpdatedAt())
                .build();
    }

    private static SiteRule toDomain(SiteRuleDO row) {
        RulePath path = RulePath.restore(row.getPath());
        SiteRule rule = switch (row.getType()) {
            case PROXY -> SiteRule.proxy(path, row.getUpstreamId(), row.getUpstreamName(), row.getWebsocket());
            case STATIC -> SiteRule.staticFiles(path, row.getSpaFallback());
        };
        return rule.withId(row.getId()).withReadTimeout(row.getReadTimeout()).withStripPrefix(row.getStripPrefix());
    }

    private static SiteRuleDO toRow(long siteId, int position, SiteRule rule) {
        SiteRuleDO row = new SiteRuleDO();
        row.setId(rule.getId());
        row.setSiteId(siteId);
        row.setPosition(position);
        row.setPath(rule.getPath().getValue());
        row.setType(rule.getType());
        row.setUpstreamId(rule.getUpstreamId());
        row.setWebsocket(rule.isWebsocket());
        row.setSpaFallback(rule.isSpaFallback());
        row.setReadTimeout(rule.getReadTimeout());
        row.setStripPrefix(rule.isStripPrefix());
        return row;
    }

    private static String[] array(List<DomainName> names) {
        return names.stream().map(DomainName::getValue).toArray(String[]::new);
    }

    private static List<String> values(List<DomainName> names) {
        return names.stream().map(DomainName::getValue).toList();
    }

    /**
     * 各项都按站点编号和顺序排列。
     */
    private static List<SiteDomain> assemble(List<SiteDO> siteRows, List<SiteHostDO> domainRows,
                                             List<SiteRuleDO> ruleRows) {
        Map<Long, List<SiteHostDO>> domainsBySite = domainRows.stream().collect(groupingBy(SiteHostDO::getSiteId));
        Map<Long, List<SiteRuleDO>> rulesBySite = ruleRows.stream().collect(groupingBy(SiteRuleDO::getSiteId));
        return siteRows.stream()
                .map(row -> toDomain(row, domainsBySite.getOrDefault(row.getId(), List.of()),
                        rulesBySite.getOrDefault(row.getId(), List.of())))
                .toList();
    }

    @Override
    public List<SiteDomain> findAll() {
        return assemble(sites.selectAllWithOwner(),
                domains.selectList(Wrappers.<SiteHostDO>lambdaQuery()
                        .orderByAsc(SiteHostDO::getSiteId, SiteHostDO::getPosition)),
                rules.selectWithUpstream(null));
    }

    @Override
    public List<SiteDomain> findByOwner(long ownerId) {
        return assemble(sites.selectByOwnerWithOwner(ownerId), domains.selectByOwner(ownerId),
                rules.selectWithUpstreamByOwner(ownerId));
    }

    @Override
    public Optional<SiteDomain> findById(long id) {
        return Optional.ofNullable(sites.selectWithOwner(id))
                .map(row -> toDomain(row, domains.selectList(Wrappers.<SiteHostDO>lambdaQuery()
                                .eq(SiteHostDO::getSiteId, id).orderByAsc(SiteHostDO::getPosition)),
                        rules.selectWithUpstream(id)));
    }

    @Override
    public List<SiteSearchHit> search(SearchKeyword keyword, Long ownerId, int limit) {
        String value = keyword.getValue();
        return sites.search(value, LikePatterns.prefix(value), LikePatterns.contains(value), ownerId, limit).stream()
                .map(row -> new SiteSearchHit(row.getId(), row.getName(), row.getOwnerName(), row.getExternalRef(),
                        row.getDomainCount(), row.getMatchedDomain(), row.getMatchedDomainCount()))
                .toList();
    }

    @Override
    public long count(Long ownerId) {
        return sites.selectCount(Wrappers.<SiteDO>lambdaQuery().eq(ownerId != null, SiteDO::getOwnerId, ownerId));
    }

    @Override
    public boolean isOwner(long siteId, long userId) {
        return sites.exists(Wrappers.<SiteDO>lambdaQuery().eq(SiteDO::getId, siteId).eq(SiteDO::getOwnerId, userId));
    }

    @Override
    public List<String> findOccupied(List<DomainName> names, Long exceptSiteId) {
        return domains.selectList(Wrappers.<SiteHostDO>lambdaQuery()
                        .in(SiteHostDO::getDomain, values(names))
                        .ne(exceptSiteId != null, SiteHostDO::getSiteId, exceptSiteId)
                        .orderByAsc(SiteHostDO::getDomain)).stream()
                .map(SiteHostDO::getDomain).toList();
    }

    @Override
    public Optional<Long> findIdByExternalRef(long ownerId, String externalRef) {
        return Optional.ofNullable(sites.selectOne(Wrappers.<SiteDO>lambdaQuery()
                .eq(SiteDO::getOwnerId, ownerId).eq(SiteDO::getExternalRef, externalRef))).map(SiteDO::getId);
    }

    @Override
    public Map<DomainName, Long> findSiteIds(List<DomainName> names) {
        return names.isEmpty() ? Map.of() : domains.selectList(Wrappers.<SiteHostDO>lambdaQuery()
                        .in(SiteHostDO::getDomain, values(names))).stream()
                .collect(toMap(row -> DomainName.restore(row.getDomain()), SiteHostDO::getSiteId));
    }

    @Override
    public Optional<String> findNameByDomain(DomainName domain) {
        return Optional.ofNullable(sites.selectNameByDomain(domain.getValue()));
    }

    @Override
    public long add(SiteDomain site) {
        SiteDO row = toRow(site);
        sites.insert(row);
        domains.upsertAll(row.getId(), 0, array(site.getDomains()));
        saveRules(row.getId(), site.getRules());
        return row.getId();
    }

    @Override
    public void update(SiteDomain site) {
        long siteId = site.getId();
        sites.updateDefinition(toRow(site));
        // 保留的域名不能先删后加,否则它的证书会被一起删除
        domains.delete(Wrappers.<SiteHostDO>lambdaQuery()
                .eq(SiteHostDO::getSiteId, siteId)
                .notIn(SiteHostDO::getDomain, values(site.getDomains())));
        domains.upsertAll(siteId, 0, array(site.getDomains()));
        // 规则也不能先删后加,否则编号会变,Kong 的服务名和限流计数都跟着变
        List<Long> kept = site.getRules().stream().map(SiteRule::getId).filter(Objects::nonNull).toList();
        rules.delete(Wrappers.<SiteRuleDO>lambdaQuery()
                .eq(SiteRuleDO::getSiteId, siteId)
                .notIn(!kept.isEmpty(), SiteRuleDO::getId, kept));
        saveRules(siteId, site.getRules());
    }

    @Override
    public void remove(long id) {
        sites.deleteById(id);
    }

    @Override
    public void addDomains(long siteId, List<DomainName> added) {
        domains.upsertAll(siteId, domains.selectNextPosition(siteId), array(added));
        sites.touch(siteId);
    }

    @Override
    public void removeDomain(long siteId, DomainName domain) {
        domains.delete(Wrappers.<SiteHostDO>lambdaQuery()
                .eq(SiteHostDO::getSiteId, siteId).eq(SiteHostDO::getDomain, domain.getValue()));
        sites.touch(siteId);
    }

    @Override
    public void moveDomains(List<DomainName> moved, long fromSiteId, long toSiteId) {
        domains.move(fromSiteId, toSiteId, domains.selectNextPosition(toSiteId), array(moved));
        sites.touch(fromSiteId);
        sites.touch(toSiteId);
    }

    /**
     * 有编号的规则原地修改,没有的新增。交换两条规则的路径或顺序时,唯一约束在提交前才检查。
     * 0.3.0 起访问控制保存在 plugin_configs,不再写 require_key 和 limit_* 列。
     */
    private void saveRules(long siteId, List<SiteRule> siteRules) {
        for (int i = 0; i < siteRules.size(); i++) {
            SiteRuleDO row = toRow(siteId, i, siteRules.get(i));
            if (row.getId() == null) {
                rules.insert(row);
            } else if (rules.updateDefinition(row) != 1) {
                throw new IllegalStateException("规则 " + row.getId() + " 不属于站点 " + siteId);
            }
        }
    }
}
