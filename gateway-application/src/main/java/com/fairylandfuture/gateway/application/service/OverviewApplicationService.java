package com.fairylandfuture.gateway.application.service;

import com.fairylandfuture.gateway.application.contract.result.overview.OverviewResult.CertificateCounts;
import com.fairylandfuture.gateway.application.contract.result.overview.OverviewResult;
import com.fairylandfuture.gateway.application.contract.shared.CurrentUser;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.CertificateSummary;
import com.fairylandfuture.gateway.domain.repository.CertificateRepository;
import com.fairylandfuture.gateway.domain.repository.SiteRepository;
import com.fairylandfuture.gateway.domain.repository.UpstreamRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * 汇总站点、域名、后端和证书的数量。只查询,不修改数据。
 */
@Service
@RequiredArgsConstructor
public class OverviewApplicationService {

    private final SiteRepository sites;
    private final UpstreamRepository upstreams;
    private final CertificateRepository certificates;

    /**
     * 管理员统计全部站点,普通用户只统计自己的。后端所有用户都能查看,数量不区分所有者。
     */
    public OverviewResult overview(CurrentUser caller) {
        Long ownerId = caller.isAdmin() ? null : caller.getUserId();
        CertificateSummary summary = certificates.summarize(ownerId);
        // 每个域名一张证书,还没有建立记录的也算在内
        return new OverviewResult(sites.count(ownerId), summary.getTotal(), upstreams.count(),
                CertificateCounts.of(summary));
    }
}
