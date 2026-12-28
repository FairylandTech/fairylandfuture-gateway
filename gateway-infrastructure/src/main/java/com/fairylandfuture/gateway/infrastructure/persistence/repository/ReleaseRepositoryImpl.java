package com.fairylandfuture.gateway.infrastructure.persistence.repository;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fairylandfuture.gateway.domain.model.release.ReleaseDomain;
import com.fairylandfuture.gateway.domain.port.StagedRelease;
import com.fairylandfuture.gateway.domain.repository.ReleaseRepository;
import com.fairylandfuture.gateway.infrastructure.persistence.dataobject.release.ReleaseDO;
import com.fairylandfuture.gateway.infrastructure.persistence.dataobject.site.SiteDO;
import com.fairylandfuture.gateway.infrastructure.persistence.mapper.ReleaseMapper;
import com.fairylandfuture.gateway.infrastructure.persistence.mapper.SiteMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
@RequiredArgsConstructor
class ReleaseRepositoryImpl implements ReleaseRepository {

    private final ReleaseMapper releases;
    private final SiteMapper sites;

    @Override
    public boolean lockSite(long siteId) {
        return sites.selectIdForUpdate(siteId) != null;
    }

    @Override
    public List<ReleaseDomain> findAll(long siteId) {
        Integer current = findCurrent(siteId).orElse(null);
        return releases.selectList(Wrappers.<ReleaseDO>lambdaQuery()
                        .eq(ReleaseDO::getSiteId, siteId).orderByDesc(ReleaseDO::getNumber)).stream()
                .map(row -> ReleaseDomain.builder()
                        .id(row.getId())
                        .siteId(row.getSiteId())
                        .number(row.getNumber())
                        .size(row.getSize())
                        .fileCount(row.getFileCount())
                        .sha256(row.getSha256())
                        .current(row.getNumber().equals(current))
                        .enabled(row.getEnabled())
                        .createdAt(row.getCreatedAt())
                        .updatedAt(row.getUpdatedAt())
                        .build())
                .toList();
    }

    @Override
    public void add(long siteId, int number, StagedRelease release) {
        ReleaseDO row = new ReleaseDO();
        row.setSiteId(siteId);
        row.setNumber(number);
        row.setSize(release.getSize());
        row.setFileCount(release.getFileCount());
        row.setSha256(release.getSha256());
        releases.insert(row);
    }

    @Override
    public void remove(long siteId, int number) {
        releases.delete(Wrappers.<ReleaseDO>lambdaQuery()
                .eq(ReleaseDO::getSiteId, siteId).eq(ReleaseDO::getNumber, number));
    }

    @Override
    public void setCurrent(long siteId, int number) {
        // 不用 updateById:切换版本不算修改站点,updated_at 保持不变
        sites.update(Wrappers.<SiteDO>lambdaUpdate()
                .set(SiteDO::getCurrentRelease, number).eq(SiteDO::getId, siteId));
    }

    @Override
    public Optional<Integer> findCurrent(long siteId) {
        return Optional.ofNullable(sites.selectById(siteId)).map(SiteDO::getCurrentRelease);
    }

    @Override
    public List<Long> findPublishedSiteIds() {
        return sites.selectList(Wrappers.<SiteDO>lambdaQuery()
                        .isNotNull(SiteDO::getCurrentRelease).orderByAsc(SiteDO::getId)).stream()
                .map(SiteDO::getId).toList();
    }
}
