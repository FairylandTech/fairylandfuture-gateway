package com.fairylandfuture.gateway.domain.model.site.valueobject;

import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * 按关键字找到的站点。名称、外部标识或任意一个域名匹配即可,一个站点只出现一次。
 */
@Getter
@AllArgsConstructor
public class SiteSearchHit {

    private final long id;
    private final String name;
    private final String ownerName;
    private final String externalRef;
    private final long domainCount;
    /**
     * 按绑定顺序第一个匹配的域名。没有域名匹配,只有名称或外部标识匹配时为 null。
     */
    private final String matchedDomain;
    private final long matchedDomainCount;
}
