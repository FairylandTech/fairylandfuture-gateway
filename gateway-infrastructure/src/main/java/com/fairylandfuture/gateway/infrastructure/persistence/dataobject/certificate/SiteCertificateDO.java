package com.fairylandfuture.gateway.infrastructure.persistence.dataobject.certificate;

import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/**
 * 站点的域名和它的证书状态,关联查询的结果。域名还没有建立证书记录时,证书的字段都为 null。
 */
@Getter
@Setter
public class SiteCertificateDO {

    /**
     * site_domains 的主键。
     */
    private Long id;
    private String domain;
    private Long siteId;
    private String siteName;
    private String ownerName;
    private Instant expiresAt;
    private Instant nextAttemptAt;
    private String lastError;
    private Instant lastAttemptAt;
    private Boolean waitingDns;
}
