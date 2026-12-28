package com.fairylandfuture.gateway.application.testkit;

import com.fairylandfuture.gateway.application.testkit.Rows.ReleaseRow;
import com.fairylandfuture.gateway.domain.model.release.ReleaseDomain;
import com.fairylandfuture.gateway.domain.port.StagedRelease;
import com.fairylandfuture.gateway.domain.repository.ReleaseRepository;

import java.util.Comparator;
import java.util.List;
import java.util.Optional;

final class MemoryReleaseRepository implements ReleaseRepository {

    private final MemoryDatabase database;

    MemoryReleaseRepository(MemoryDatabase database) {
        this.database = database;
    }

    /**
     * 事务一直持有整个数据库的锁,同一站点的发布和切换自然依次执行,这里只用确认站点存在。
     */
    @Override
    public boolean lockSite(long siteId) {
        return database.sites.exists(row -> row.id == siteId);
    }

    @Override
    public List<ReleaseDomain> findAll(long siteId) {
        Integer current = findCurrent(siteId).orElse(null);
        return database.releases.stream().filter(row -> row.siteId == siteId)
                .sorted(Comparator.comparingInt((ReleaseRow row) -> row.number).reversed())
                .map(row -> ReleaseDomain.builder().id(row.id).siteId(row.siteId).number(row.number).size(row.size)
                        .fileCount(row.fileCount).sha256(row.sha256)
                        .current(current != null && current == row.number).enabled(row.enabled)
                        .createdAt(row.createdAt).updatedAt(row.updatedAt).build())
                .toList();
    }

    @Override
    public void add(long siteId, int number, StagedRelease release) {
        ReleaseRow row = new ReleaseRow();
        row.siteId = siteId;
        row.number = number;
        row.size = release.getSize();
        row.fileCount = release.getFileCount();
        row.sha256 = release.getSha256();
        database.releases.insert(row);
    }

    @Override
    public void remove(long siteId, int number) {
        database.releases.delete(row -> row.siteId == siteId && row.number == number);
    }

    @Override
    public void setCurrent(long siteId, int number) {
        // 切换版本不算修改站点,updated_at 不变
        database.sites.find(row -> row.id == siteId).ifPresent(row -> row.currentRelease = number);
    }

    @Override
    public Optional<Integer> findCurrent(long siteId) {
        return database.sites.find(row -> row.id == siteId).map(row -> row.currentRelease);
    }

    @Override
    public List<Long> findPublishedSiteIds() {
        return database.sites.stream().filter(row -> row.currentRelease != null).map(row -> row.id).toList();
    }
}
