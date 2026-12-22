package com.fairylandfuture.gateway.application.testkit;

import com.fairylandfuture.gateway.application.testkit.Rows.UpstreamRow;
import com.fairylandfuture.gateway.domain.model.search.valueobject.SearchKeyword;
import com.fairylandfuture.gateway.domain.model.upstream.UpstreamDomain;
import com.fairylandfuture.gateway.domain.model.upstream.valueobject.Target;
import com.fairylandfuture.gateway.domain.model.upstream.valueobject.UpstreamSearchHit;
import com.fairylandfuture.gateway.domain.repository.UpstreamRepository;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

final class MemoryUpstreamRepository implements UpstreamRepository {

    private final MemoryDatabase database;

    MemoryUpstreamRepository(MemoryDatabase database) {
        this.database = database;
    }

    private static UpstreamDomain toDomain(UpstreamRow row) {
        return UpstreamDomain.builder().id(row.id).name(row.name).targets(row.targets).enabled(row.enabled)
                .createdAt(row.createdAt).updatedAt(row.updatedAt).build();
    }

    /**
     * 地址完全相同,或者只填写主机时也算完全相同。
     */
    private static int rank(Target target, String keyword) {
        return target.getHost().equals(keyword) ? Matching.EXACT : Matching.rankExactCase(target.toString(), keyword);
    }

    @Override
    public List<UpstreamDomain> findAll() {
        return database.upstreams.stream().map(MemoryUpstreamRepository::toDomain).toList();
    }

    @Override
    public Optional<UpstreamDomain> findById(long id) {
        return database.upstreams.find(row -> row.id == id).map(MemoryUpstreamRepository::toDomain);
    }

    @Override
    public List<UpstreamSearchHit> search(SearchKeyword keyword, int limit) {
        String value = keyword.getValue();
        List<Hit> hits = new ArrayList<>();
        for (UpstreamRow row : database.upstreams.rows()) {
            // 只有地址里包含关键字的才算匹配,所以只填写主机的完全相同也在其中
            List<Target> matched = row.targets.stream().filter(target -> target.toString().contains(value)).toList();
            int targetRank = matched.stream().mapToInt(target -> rank(target, value)).min().orElse(Matching.NONE);
            int rank = Math.min(targetRank, Matching.rank(row.name, value));
            if (rank < Matching.NONE) {
                hits.add(new Hit(rank, row, matched.isEmpty() ? null : matched.getFirst().toString()));
            }
        }
        return hits.stream()
                .sorted(Comparator.comparingInt((Hit hit) -> hit.rank).thenComparing(hit -> hit.row.name)
                        .thenComparingLong(hit -> hit.row.id))
                .limit(limit)
                .map(hit -> new UpstreamSearchHit(hit.row.id, hit.row.name, hit.row.targets, hit.matchedTarget))
                .toList();
    }

    @Override
    public long count() {
        return database.upstreams.size();
    }

    @Override
    public Optional<Long> findIdByName(String name) {
        return database.upstreams.find(row -> row.name.equals(name)).map(row -> row.id);
    }

    @Override
    public List<String> findSiteNamesUsing(long id) {
        return database.siteRules.stream().filter(rule -> Objects.equals(rule.upstreamId, id))
                .map(rule -> database.sites.get(rule.siteId).name).distinct().sorted().toList();
    }

    @Override
    public long add(UpstreamDomain upstream) {
        UpstreamRow row = new UpstreamRow();
        row.name = upstream.getName();
        row.targets = List.copyOf(upstream.getTargets());
        return database.upstreams.insert(row).id;
    }

    @Override
    public void update(UpstreamDomain upstream) {
        database.upstreams.find(row -> row.id == upstream.getId())
                .ifPresent(found -> database.upstreams.update(found, row -> {
                    row.name = upstream.getName();
                    row.targets = List.copyOf(upstream.getTargets());
                    row.updatedAt = database.now();
                }));
    }

    @Override
    public void remove(long id) {
        database.upstreams.delete(row -> row.id == id);
    }

    private static final class Hit {

        private final int rank;
        private final UpstreamRow row;
        private final String matchedTarget;

        private Hit(int rank, UpstreamRow row, String matchedTarget) {
            this.rank = rank;
            this.row = row;
            this.matchedTarget = matchedTarget;
        }
    }
}
