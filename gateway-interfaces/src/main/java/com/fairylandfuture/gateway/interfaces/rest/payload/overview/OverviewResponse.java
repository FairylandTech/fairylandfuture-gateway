package com.fairylandfuture.gateway.interfaces.rest.payload.overview;

import com.fairylandfuture.gateway.application.contract.result.overview.OverviewResult;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * 总览。管理员得到整个网关的数量,普通用户得到自己站点的。
 */
@Getter
@AllArgsConstructor
public class OverviewResponse {

    @Schema(description = "站点的数量")
    private final long sites;
    @Schema(description = "域名的数量")
    private final long domains;
    @Schema(description = "后端的数量。后端所有用户都能查看,这个数量不区分所有者")
    private final long upstreams;
    @Schema(description = "证书按状态的数量")
    private final CertificateCounts certificates;

    public static OverviewResponse of(OverviewResult overview) {
        OverviewResult.CertificateCounts counts = overview.getCertificates();
        return new OverviewResponse(overview.getSites(), overview.getDomains(), overview.getUpstreams(),
                new CertificateCounts(counts.getActive(), counts.getPending(), counts.getFailed(),
                        counts.getExpired(), counts.getRenewalFailing(), counts.getWaitingDns()));
    }

    /**
     * 每个域名一张证书,还没有开始申请的算作等待签发,所以 active、pending、failed、expired 相加等于域名的数量。
     */
    @Getter
    @AllArgsConstructor
    public static class CertificateCounts {

        @Schema(description = "ACTIVE 有效的数量")
        private final long active;
        @Schema(description = "PENDING 等待签发的数量")
        private final long pending;
        @Schema(description = "FAILED 从未签发成功的数量")
        private final long failed;
        @Schema(description = "EXPIRED 已过期且续期没有成功的数量")
        private final long expired;
        @Schema(description = "证书有效,但最近一次续期失败的数量。包含在 active 里")
        private final long renewalFailing;
        @Schema(description = "域名还没有解析到本网关,所以没有申请的数量。包含在 pending 里")
        private final long waitingDns;
    }
}
