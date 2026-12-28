package com.fairylandfuture.gateway.application.testkit;

import com.fairylandfuture.gateway.application.testkit.Rows.SiteDomainRow;
import com.fairylandfuture.gateway.application.testkit.Rows.SiteRow;
import com.fairylandfuture.gateway.application.testkit.Rows.SiteRuleRow;
import com.fairylandfuture.gateway.domain.model.search.valueobject.SearchKeyword;
import com.fairylandfuture.gateway.domain.model.site.SiteDomain;
import com.fairylandfuture.gateway.domain.model.site.valueobject.DomainName;
import com.fairylandfuture.gateway.domain.model.site.valueobject.RulePath;
import com.fairylandfuture.gateway.domain.model.site.valueobject.SiteRule;
import com.fairylandfuture.gateway.domain.model.site.valueobject.SiteSearchHit;
import com.fairylandfuture.gateway.domain.repository.SiteRepository;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

final class MemorySiteRepository implements SiteRepository {

    private final MemoryDatabase database;

    MemorySiteRepository(MemoryDatabase database) {
        this.database = database;
    }

    private static Set<String> values(List<DomainName> names) {
        return names.stream().map(DomainName::getValue).collect(Collectors.toSet());
    }

    private SiteDomain toDomain(SiteRow row) {
        return SiteDomain.builder()
                .id(row.id)
                .name(row.name)
                .ownerId(row.ownerId)
                .ownerName(database.users.get(row.ownerId).name)
                .domains(database.domainsOf(row.id).stream().map(domain -> DomainName.restore(domain.domain)).toList())
                .forceHttps(row.forceHttps)
                .rules(database.rulesOf(row.id).stream().map(this::toDomain).toList())
                .currentRelease(row.currentRelease)
                .externalRef(row.externalRef)
                .enabled(row.enabled)
                .createdAt(row.createdAt)
                .updatedAt(row.updatedAt)
                .build();
    }

    private SiteRule toDomain(SiteRuleRow row) {
        RulePath path = RulePath.restore(row.path);
        SiteRule rule = switch (row.type) {
            case PROXY -> SiteRule.proxy(path, row.upstreamId, database.upstreams.get(row.upstreamId).name,
                    row.websocket);
            case STATIC -> SiteRule.staticFiles(path, row.spaFallback);
        };
        return rule.withId(row.id).withReadTimeout(row.readTimeout).withStripPrefix(row.stripPrefix);
    }

    @Override
    public List<SiteDomain> findAll() {
        return database.sites.stream().map(this::toDomain).toList();
    }

    @Override
    public List<SiteDomain> findByOwner(long ownerId) {
        return database.sites.stream().filter(row -> row.ownerId == ownerId).map(this::toDomain).toList();
    }

    @Override
    public Optional<SiteDomain> findById(long id) {
        return database.sites.find(row -> row.id == id).map(this::toDomain);
    }

    @Override
    public List<SiteSearchHit> search(SearchKeyword keyword, Long ownerId, int limit) {
        String value = keyword.getValue();
        List<Hit> hits = new ArrayList<>();
        for (SiteRow row : database.sites.rows()) {
            if (ownerId != null && row.ownerId != ownerId) {
                continue;
            }
            List<SiteDomainRow> domains = database.domainsOf(row.id);
            List<SiteDomainRow> matched = domains.stream().filter(domain -> domain.domain.contains(value)).toList();
            int domainRank = matched.stream().mapToInt(domain -> Matching.rankExactCase(domain.domain, value)).min()
                    .orElse(Matching.NONE);
            int rank = Math.min(domainRank,
                    Math.min(Matching.rank(row.name, value), Matching.rank(row.externalRef, value)));
            if (rank < Matching.NONE) {
                hits.add(new Hit(rank, new SiteSearchHit(row.id, row.name, database.users.get(row.ownerId).name,
                        row.externalRef, domains.size(), matched.isEmpty() ? null : matched.getFirst().domain,
                        matched.size())));
            }
        }
        return hits.stream()
                .sorted(Comparator.comparingInt((Hit hit) -> hit.rank).thenComparing(hit -> hit.site.getName())
                        .thenComparingLong(hit -> hit.site.getId()))
                .limit(limit).map(hit -> hit.site).toList();
    }

    @Override
    public long count(Long ownerId) {
        return database.sites.stream().filter(row -> ownerId == null || row.ownerId == ownerId).count();
    }

    @Override
    public boolean isOwner(long siteId, long userId) {
        return database.sites.exists(row -> row.id == siteId && row.ownerId == userId);
    }

    @Override
    public Optional<Long> findIdByExternalRef(long ownerId, String externalRef) {
        return database.sites.find(row -> row.ownerId == ownerId && Objects.equals(row.externalRef, externalRef)
                        && externalRef != null)
                .map(row -> row.id);
    }

    @Override
    public List<String> findOccupied(List<DomainName> domains, Long exceptSiteId) {
        MemoryDatabase.requireNotEmpty(domains, "findOccupied");
        Set<String> names = values(domains);
        return database.siteDomains.stream()
                .filter(row -> names.contains(row.domain) && (exceptSiteId == null || row.siteId != exceptSiteId))
                .map(row -> row.domain).sorted().toList();
    }

    @Override
    public Map<DomainName, Long> findSiteIds(List<DomainName> domains) {
        Set<String> names = values(domains);
        Map<DomainName, Long> siteIds = new LinkedHashMap<>();
        database.siteDomains.stream().filter(row -> names.contains(row.domain))
                .forEach(row -> siteIds.put(DomainName.restore(row.domain), row.siteId));
        return siteIds;
    }

    @Override
    public Optional<String> findNameByDomain(DomainName domain) {
        return database.siteDomains.find(row -> row.domain.equals(domain.getValue()))
                .map(row -> database.sites.get(row.siteId).name);
    }

    @Override
    public long add(SiteDomain site) {
        SiteRow row = new SiteRow();
        row.name = site.getName();
        row.ownerId = site.getOwnerId();
        row.forceHttps = site.isForceHttps();
        row.externalRef = site.getExternalRef();
        database.sites.insert(row);
        upsertDomains(row.id, 0, site.getDomains());
        saveRules(row.id, site.getRules());
        return row.id;
    }

    @Override
    public void update(SiteDomain site) {
        long siteId = site.getId();
        database.sites.find(row -> row.id == siteId).ifPresent(found -> database.sites.update(found, row -> {
            row.name = site.getName();
            row.ownerId = site.getOwnerId();
            row.forceHttps = site.isForceHttps();
            row.externalRef = site.getExternalRef();
            row.updatedAt = database.now();
        }));
        // 保留的域名不能先删后加,否则它的证书会被级联删除
        MemoryDatabase.requireNotEmpty(site.getDomains(), "update 删除多余的域名");
        Set<String> keptDomains = values(site.getDomains());
        database.siteDomains.delete(row -> row.siteId == siteId && !keptDomains.contains(row.domain));
        upsertDomains(siteId, 0, site.getDomains());
        // 规则也只删除没有保留的:编号不变,规则上的插件设置才不会被级联删除
        Set<Long> keptRules = site.getRules().stream().map(SiteRule::getId).filter(Objects::nonNull)
                .collect(Collectors.toSet());
        database.siteRules.delete(row -> row.siteId == siteId && !keptRules.contains(row.id));
        saveRules(siteId, site.getRules());
    }

    @Override
    public void remove(long id) {
        database.sites.delete(row -> row.id == id);
    }

    @Override
    public void addDomains(long siteId, List<DomainName> domains) {
        upsertDomains(siteId, nextPosition(siteId), domains);
        touch(siteId);
    }

    @Override
    public void removeDomain(long siteId, DomainName domain) {
        database.siteDomains.delete(row -> row.siteId == siteId && row.domain.equals(domain.getValue()));
        touch(siteId);
    }

    @Override
    public void moveDomains(List<DomainName> domains, long fromSiteId, long toSiteId) {
        int first = nextPosition(toSiteId);
        Instant now = database.now();
        for (int i = 0; i < domains.size(); i++) {
            String domain = domains.get(i).getValue();
            int position = first + i;
            // 只改所属的站点,不删除记录,证书留在原处
            database.siteDomains.find(row -> row.siteId == fromSiteId && row.domain.equals(domain))
                    .ifPresent(found -> database.siteDomains.update(found, row -> {
                        row.siteId = toSiteId;
                        row.position = position;
                        row.updatedAt = now;
                    }));
        }
        touch(fromSiteId);
        touch(toSiteId);
    }

    /**
     * 相当于 insert ... on conflict (domain) do update set position:已有的域名只更新顺序,不改变所属的站点。
     */
    private void upsertDomains(long siteId, int first, List<DomainName> domains) {
        for (int i = 0; i < domains.size(); i++) {
            String domain = domains.get(i).getValue();
            int position = first + i;
            Optional<SiteDomainRow> existing = database.siteDomains.find(row -> row.domain.equals(domain));
            if (existing.isPresent()) {
                // Postgres 先为要插入的行取编号,再发现冲突,所以已有的域名也用掉一个编号
                database.siteDomains.nextId();
                database.siteDomains.update(existing.get(), row -> {
                    row.position = position;
                    row.updatedAt = database.now();
                });
            } else {
                SiteDomainRow row = new SiteDomainRow();
                row.domain = domain;
                row.siteId = siteId;
                row.position = position;
                database.siteDomains.insert(row);
            }
        }
    }

    /**
     * 有编号的规则原地修改,没有的新增。顺序和路径的唯一约束在提交时才检查,所以可以交换。
     */
    private void saveRules(long siteId, List<SiteRule> rules) {
        for (int i = 0; i < rules.size(); i++) {
            SiteRule rule = rules.get(i);
            int position = i;
            if (rule.getId() == null) {
                SiteRuleRow row = new SiteRuleRow();
                row.siteId = siteId;
                write(row, position, rule);
                database.siteRules.insert(row);
                continue;
            }
            SiteRuleRow existing = database.siteRules.find(row -> row.id == rule.getId() && row.siteId == siteId)
                    .orElseThrow(() -> new IllegalStateException("规则 " + rule.getId() + " 不属于站点 " + siteId));
            database.siteRules.update(existing, row -> {
                write(row, position, rule);
                row.updatedAt = database.now();
            });
        }
    }

    private static void write(SiteRuleRow row, int position, SiteRule rule) {
        row.position = position;
        row.path = rule.getPath().getValue();
        row.type = rule.getType();
        row.upstreamId = rule.getUpstreamId();
        row.websocket = rule.isWebsocket();
        row.spaFallback = rule.isSpaFallback();
        row.readTimeout = rule.getReadTimeout();
        row.stripPrefix = rule.isStripPrefix();
    }

    private int nextPosition(long siteId) {
        return database.siteDomains.stream().filter(row -> row.siteId == siteId).mapToInt(row -> row.position + 1)
                .max().orElse(0);
    }

    private void touch(long siteId) {
        database.sites.find(row -> row.id == siteId).ifPresent(row -> row.updatedAt = database.now());
    }

    private static final class Hit {

        private final int rank;
        private final SiteSearchHit site;

        private Hit(int rank, SiteSearchHit site) {
            this.rank = rank;
            this.site = site;
        }
    }
}
