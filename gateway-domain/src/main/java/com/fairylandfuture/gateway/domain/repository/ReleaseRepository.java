package com.fairylandfuture.gateway.domain.repository;

import com.fairylandfuture.gateway.domain.model.release.ReleaseDomain;
import com.fairylandfuture.gateway.domain.port.StagedRelease;

import java.util.List;
import java.util.Optional;

public interface ReleaseRepository {

    /**
     * 锁定站点,直到事务结束。同一站点的发布和切换依次执行。站点不存在时返回 false。
     */
    boolean lockSite(long siteId);

    /**
     * 新版本在前。
     */
    List<ReleaseDomain> findAll(long siteId);

    void add(long siteId, int number, StagedRelease release);

    void remove(long siteId, int number);

    void setCurrent(long siteId, int number);

    Optional<Integer> findCurrent(long siteId);

    /**
     * 发布过静态文件的全部站点。
     */
    List<Long> findPublishedSiteIds();
}
