package com.fairylandfuture.gateway.application.contract.result.overview;

import com.fairylandfuture.gateway.domain.model.certificate.valueobject.CertificateSummary;
import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * 当前用户能看到的站点、域名、后端和证书的数量。
 */
@Getter
@AllArgsConstructor
public class OverviewResult {

    private final long sites;
    private final long domains;
    private final long upstreams;
    private final CertificateCounts certificates;

    /**
     * 四种状态相加等于域名的数量。renewalFailing 包含在 active 里,waitingDns 包含在 pending 里。
     */
    @Getter
    @AllArgsConstructor
    public static class CertificateCounts {

        private final long active;
        private final long pending;
        private final long failed;
        private final long expired;
        private final long renewalFailing;
        private final long waitingDns;

        public static CertificateCounts of(CertificateSummary summary) {
            return new CertificateCounts(summary.getActive(), summary.getPending(), summary.getFailed(),
                    summary.getExpired(), summary.getRenewalFailing(), summary.getWaitingDns());
        }
    }
}
