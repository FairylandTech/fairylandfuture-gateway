package com.fairylandfuture.gateway.infrastructure.persistence.repository;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fairylandfuture.gateway.domain.model.search.valueobject.SearchKeyword;
import com.fairylandfuture.gateway.domain.model.upstream.UpstreamDomain;
import com.fairylandfuture.gateway.domain.model.upstream.valueobject.Target;
import com.fairylandfuture.gateway.domain.model.upstream.valueobject.UpstreamSearchHit;
import com.fairylandfuture.gateway.domain.repository.UpstreamRepository;
import com.fairylandfuture.gateway.infrastructure.persistence.dataobject.upstream.UpstreamDO;
import com.fairylandfuture.gateway.infrastructure.persistence.dataobject.upstream.UpstreamSearchDO;
import com.fairylandfuture.gateway.infrastructure.persistence.dataobject.upstream.UpstreamTargetDO;
import com.fairylandfuture.gateway.infrastructure.persistence.mapper.UpstreamMapper;
import com.fairylandfuture.gateway.infrastructure.persistence.mapper.UpstreamTargetMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static java.util.stream.Collectors.groupingBy;

@Repository
@RequiredArgsConstructor
class UpstreamRepositoryImpl implements UpstreamRepository {

    private final UpstreamMapper upstreams;
    private final UpstreamTargetMapper targets;

    private static UpstreamDomain toDomain(UpstreamDO row, List<UpstreamTargetDO> targets) {
        return UpstreamDomain.builder()
                .id(row.getId())
                .name(row.getName())
                .targets(targets.stream().map(target -> new Target(target.getHost(), target.getPort())).toList())
                .enabled(row.getEnabled())
                .createdAt(row.getCreatedAt())
                .updatedAt(row.getUpdatedAt())
                .build();
    }

    @Override
    public List<UpstreamDomain> findAll() {
        Map<Long, List<UpstreamTargetDO>> targetsById = targets.selectList(Wrappers.<UpstreamTargetDO>lambdaQuery()
                        .orderByAsc(UpstreamTargetDO::getUpstreamId, UpstreamTargetDO::getPosition)).stream()
                .collect(groupingBy(UpstreamTargetDO::getUpstreamId));
        return upstreams.selectList(Wrappers.<UpstreamDO>lambdaQuery().orderByAsc(UpstreamDO::getId)).stream()
                .map(row -> toDomain(row, targetsById.getOrDefault(row.getId(), List.of()))).toList();
    }

    /**
     * 先找出匹配的后端,再读取它们的地址。
     */
    @Override
    public List<UpstreamSearchHit> search(SearchKeyword keyword, int limit) {
        String value = keyword.getValue();
        List<UpstreamSearchDO> rows =
                upstreams.search(value, LikePatterns.prefix(value), LikePatterns.contains(value), limit);
        if (rows.isEmpty()) {
            return List.of();
        }
        Map<Long, List<UpstreamTargetDO>> targetsById = targets.selectList(Wrappers.<UpstreamTargetDO>lambdaQuery()
                        .in(UpstreamTargetDO::getUpstreamId, rows.stream().map(UpstreamSearchDO::getId).toList())
                        .orderByAsc(UpstreamTargetDO::getUpstreamId, UpstreamTargetDO::getPosition)).stream()
                .collect(groupingBy(UpstreamTargetDO::getUpstreamId));
        return rows.stream()
                .map(row -> new UpstreamSearchHit(row.getId(), row.getName(),
                        targetsById.getOrDefault(row.getId(), List.of()).stream()
                                .map(target -> new Target(target.getHost(), target.getPort())).toList(),
                        row.getMatchedTarget()))
                .toList();
    }

    @Override
    public long count() {
        return upstreams.selectCount(null);
    }

    @Override
    public Optional<UpstreamDomain> findById(long id) {
        return Optional.ofNullable(upstreams.selectById(id))
                .map(row -> toDomain(row, targets.selectList(Wrappers.<UpstreamTargetDO>lambdaQuery()
                        .eq(UpstreamTargetDO::getUpstreamId, id).orderByAsc(UpstreamTargetDO::getPosition))));
    }

    @Override
    public Optional<Long> findIdByName(String name) {
        return Optional.ofNullable(upstreams.selectOne(Wrappers.<UpstreamDO>lambdaQuery().eq(UpstreamDO::getName, name)))
                .map(UpstreamDO::getId);
    }

    @Override
    public List<String> findSiteNamesUsing(long id) {
        return upstreams.selectSiteNamesUsing(id);
    }

    @Override
    public long add(UpstreamDomain upstream) {
        UpstreamDO row = new UpstreamDO();
        row.setName(upstream.getName());
        upstreams.insert(row);
        insertTargets(row.getId(), upstream.getTargets());
        return row.getId();
    }

    @Override
    public void update(UpstreamDomain upstream) {
        UpstreamDO row = new UpstreamDO();
        row.setId(upstream.getId());
        row.setName(upstream.getName());
        upstreams.updateById(row);
        targets.delete(Wrappers.<UpstreamTargetDO>lambdaQuery().eq(UpstreamTargetDO::getUpstreamId, upstream.getId()));
        insertTargets(upstream.getId(), upstream.getTargets());
    }

    @Override
    public void remove(long id) {
        upstreams.deleteById(id);
    }

    private void insertTargets(long upstreamId, List<Target> values) {
        for (int i = 0; i < values.size(); i++) {
            UpstreamTargetDO row = new UpstreamTargetDO();
            row.setUpstreamId(upstreamId);
            row.setPosition(i);
            row.setHost(values.get(i).getHost());
            row.setPort(values.get(i).getPort());
            targets.insert(row);
        }
    }
}
