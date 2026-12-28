package com.fairylandfuture.gateway.infrastructure.persistence.dataobject.site;

import lombok.Getter;
import lombok.Setter;

/**
 * 站点的搜索结果,关联查询的结果。没有域名匹配时,matchedDomain 为 null,matchedDomainCount 为 0。
 */
@Getter
@Setter
public class SiteSearchDO {

    private Long id;
    private String name;
    private String ownerName;
    private String externalRef;
    private Long domainCount;
    private String matchedDomain;
    private Long matchedDomainCount;
}
