package com.fairylandfuture.gateway.infrastructure.persistence.dataobject.certificate;

import lombok.Getter;
import lombok.Setter;

/**
 * 证书按状态统计的数量,聚合查询的结果。
 */
@Getter
@Setter
public class CertificateSummaryDO {

    private Long active;
    private Long pending;
    private Long failed;
    private Long expired;
    private Long renewalFailing;
    private Long waitingDns;
}
