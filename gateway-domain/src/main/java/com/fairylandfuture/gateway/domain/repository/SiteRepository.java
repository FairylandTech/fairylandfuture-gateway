package com.fairylandfuture.gateway.domain.repository;

import com.fairylandfuture.gateway.domain.model.search.valueobject.SearchKeyword;
import com.fairylandfuture.gateway.domain.model.site.SiteDomain;
import com.fairylandfuture.gateway.domain.model.site.valueobject.DomainName;
import com.fairylandfuture.gateway.domain.model.site.valueobject.SiteSearchHit;

import java.util.List;
import java.util.Map;
import java.util.Optional;

public interface SiteRepository {

    /**
     * 按编号排序。
     */
    List<SiteDomain> findAll();

    /**
     * 该用户的站点,按编号排序。只读取这些站点的域名和规则。
     */
    List<SiteDomain> findByOwner(long ownerId);

    Optional<SiteDomain> findById(long id);

    /**
     * 按名称、外部标识和域名搜索,最多返回 limit 个。完全相同的在前,其次是开头相同的,最后是包含的,同一档按名称排序。
     * ownerId 为 null 时搜索全部站点,否则只搜索该用户的站点。
     */
    List<SiteSearchHit> search(SearchKeyword keyword, Long ownerId, int limit);

    /**
     * 站点的数量。ownerId 为 null 时统计全部站点,否则只统计该用户的站点。
     */
    long count(Long ownerId);

    boolean isOwner(long siteId, long userId);

    /**
     * 按调用方自己的标识查找该用户的站点。
     */
    Optional<Long> findIdByExternalRef(long ownerId, String externalRef);

    /**
     * 返回已被其他站点占用的域名。exceptSiteId 为 null 时检查全部站点。
     */
    List<String> findOccupied(List<DomainName> domains, Long exceptSiteId);

    /**
     * 这些域名分别属于哪个站点。没有被使用的不包含在结果里。
     */
    Map<DomainName, Long> findSiteIds(List<DomainName> domains);

    /**
     * 使用该域名的站点名称。
     */
    Optional<String> findNameByDomain(DomainName domain);

    /**
     * 返回新站点的编号。
     */
    long add(SiteDomain site);

    void update(SiteDomain site);

    void remove(long id);

    /**
     * 在站点已有的域名后面添加。调用前要确认它们都没有被使用。
     */
    void addDomains(long siteId, List<DomainName> domains);

    void removeDomain(long siteId, DomainName domain);

    /**
     * 把域名移到另一个站点,证书一起保留。
     */
    void moveDomains(List<DomainName> domains, long fromSiteId, long toSiteId);
}
