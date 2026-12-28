package com.fairylandfuture.gateway.domain.model.certificate.valueobject;

import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * 跨站点查询时的一条证书状态,带有它所属的站点。
 */
@Getter
@AllArgsConstructor
public class SiteCertificateStatus {

    /**
     * 域名记录的编号,翻页时使用。还没有建立证书记录的域名也有。
     */
    private final long id;
    private final long siteId;
    private final String siteName;
    private final String ownerName;
    private final CertificateStatus status;
}
