package com.fairylandfuture.gateway.domain.model.certificate.valueobject;

import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * 站点域名的证书按状态统计的数量。每个域名一张,还没有建立记录的域名算作等待签发,
 * 所以四种状态相加等于域名的数量。
 */
@Getter
@AllArgsConstructor
public class CertificateSummary {

    private final long active;
    private final long pending;
    private final long failed;
    private final long expired;
    /**
     * 证书有效,但最近一次续期失败。包含在 active 里。
     */
    private final long renewalFailing;
    /**
     * 等待签发,原因是域名还没有解析到本网关。包含在 pending 里。
     */
    private final long waitingDns;

    public long getTotal() {
        return active + pending + failed + expired;
    }
}
