package com.fairylandfuture.gateway.domain.repository;

import com.fairylandfuture.gateway.domain.model.search.valueobject.SearchKeyword;
import com.fairylandfuture.gateway.domain.model.upstream.UpstreamDomain;
import com.fairylandfuture.gateway.domain.model.upstream.valueobject.UpstreamSearchHit;

import java.util.List;
import java.util.Optional;

public interface UpstreamRepository {

    /**
     * 按编号排序。
     */
    List<UpstreamDomain> findAll();

    Optional<UpstreamDomain> findById(long id);

    /**
     * 按名称和地址(主机:端口)搜索,最多返回 limit 个。排序规则与站点的搜索相同。
     */
    List<UpstreamSearchHit> search(SearchKeyword keyword, int limit);

    long count();

    Optional<Long> findIdByName(String name);

    /**
     * 正在使用该后端的站点名称。
     */
    List<String> findSiteNamesUsing(long id);

    /**
     * 返回新后端的编号。
     */
    long add(UpstreamDomain upstream);

    void update(UpstreamDomain upstream);

    void remove(long id);
}
