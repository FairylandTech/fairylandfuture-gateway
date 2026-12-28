package com.fairylandfuture.gateway.domain.repository;

import com.fairylandfuture.gateway.domain.model.site.SiteKeyDomain;
import com.fairylandfuture.gateway.domain.model.site.valueobject.SiteAccessKey;
import com.fairylandfuture.gateway.domain.model.site.valueobject.SiteKeySecret;

import java.util.List;
import java.util.Optional;

public interface SiteKeyRepository {

    /**
     * 全部站点的密钥,按编号排序。
     */
    List<SiteAccessKey> findAllWithSecret();

    /**
     * 按编号排序。
     */
    List<SiteKeyDomain> findAll(long siteId);

    /**
     * 密钥不属于该站点时为空。
     */
    Optional<SiteKeyDomain> find(long siteId, long keyId);

    /**
     * 返回新密钥的编号。
     */
    long add(long siteId, String name, SiteKeySecret secret);

    void remove(long keyId);
}
