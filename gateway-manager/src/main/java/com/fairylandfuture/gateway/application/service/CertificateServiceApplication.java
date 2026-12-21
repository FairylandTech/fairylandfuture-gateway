package com.fairylandfuture.gateway.application.service;

import com.fairylandfuture.gateway.application.contract.command.CertificateQuery;
import com.fairylandfuture.gateway.application.contract.result.certificate.CertificateResult;
import com.fairylandfuture.gateway.application.contract.result.certificate.SiteCertificateResult;
import com.fairylandfuture.gateway.application.contract.shared.CurrentUser;
import com.fairylandfuture.gateway.common.enums.ErrorCode;
import com.fairylandfuture.gateway.common.exception.DomainException;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.CertificateFilter;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.CertificateStatus;
import com.fairylandfuture.gateway.domain.model.search.valueobject.SearchKeyword;
import com.fairylandfuture.gateway.domain.model.site.valueobject.AdminHost;
import com.fairylandfuture.gateway.domain.model.site.valueobject.DomainName;
import com.fairylandfuture.gateway.domain.repository.CertificateRepository;
import com.fairylandfuture.gateway.domain.repository.ChallengeRepository;
import com.fairylandfuture.gateway.domain.repository.SiteRepository;
import com.fairylandfuture.gateway.domain.service.CertificateRetention;
import com.fairylandfuture.gateway.domain.service.RenewalPolicy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * 查询证书状态、手动重试,以及应答域名验证。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CertificateServiceApplication {

    private static final int MAX_PAGE_SIZE = 500;

    private final CertificateRepository certificates;
    private final ChallengeRepository challenges;
    private final AdminHost adminDomain;
    private final SiteRepository sites;
    private final CertificateRetention retention;

    public List<CertificateResult> list(long siteId) {
        return findStatuses(siteId).stream().map(CertificateResult::of).toList();
    }

    /**
     * 跨站点的证书,新绑定的域名在前。管理员看到全部站点的,普通用户只看到自己站点的。
     * 只查询,不经过 ConfigPublisher。
     */
    public List<SiteCertificateResult> search(CurrentUser caller, CertificateQuery query) {
        CertificateFilter filter = CertificateFilter.builder()
                .ownerId(caller.isAdmin() ? null : caller.getUserId())
                .state(query.getState())
                .attention(query.isAttention())
                .keyword(SearchKeyword.parseOptional(query.getKeyword()).map(SearchKeyword::getValue).orElse(null))
                .before(query.getBefore())
                .limit(Math.clamp(query.getLimit(), 1, MAX_PAGE_SIZE))
                .build();
        return certificates.findStatuses(filter).stream().map(SiteCertificateResult::of).toList();
    }

    /**
     * 让站点失败的证书在后台立即重试。
     */
    public List<CertificateResult> retry(long siteId) {
        retryNow(findStatuses(siteId));
        return list(siteId);
    }

    /**
     * 只重试站点的一个域名。
     */
    public CertificateResult retry(long siteId, String input) {
        DomainName domain = DomainName.parse(input);
        retryNow(List.of(findStatus(siteId, domain)));
        return CertificateResult.of(findStatus(siteId, domain));
    }

    private CertificateStatus findStatus(long siteId, DomainName domain) {
        return findStatuses(siteId).stream().filter(status -> status.getDomain().equals(domain.getValue())).findFirst()
                .orElseThrow(() -> DomainException.notFound(ErrorCode.DOMAIN_NOT_FOUND,
                        "站点 " + siteId + " 没有域名 " + domain, Map.of("domains", List.of(domain.getValue()))));
    }

    private List<CertificateStatus> findStatuses(long siteId) {
        List<CertificateStatus> statuses = certificates.findStatuses(siteId);
        if (statuses.isEmpty() && sites.findById(siteId).isEmpty()) {
            throw DomainException.siteNotFound(siteId);
        }
        return statuses;
    }

    /**
     * 管理域名的证书。没有设置管理域名或还没开始申请时为空。
     */
    public Optional<CertificateResult> findAdminDomainStatus() {
        return adminDomain.getName().map(DomainName::getValue).flatMap(certificates::findStatus)
                .map(CertificateResult::of);
    }

    public CertificateResult retryAdminDomain() {
        DomainName domain = adminDomain.getName().orElseThrow(() -> DomainException.notFound("没有设置管理域名"));
        retryNow(certificates.findStatus(domain.getValue()).stream().toList());
        return findAdminDomainStatus().orElseThrow();
    }

    public Optional<String> answerChallenge(String token) {
        return challenges.findKeyAuthorization(token);
    }

    /**
     * 清理已经过了保留时间的证书。
     */
    public void purgeRetained() {
        int purged = certificates.purgeRetained(retention.cutoff());
        if (purged > 0) {
            log.info("已清理 {} 张移除域名后保留的证书", purged);
        }
    }

    /**
     * 冷却时间按域名计算:只要有一个可以重试就安排重试,全部都不能重试时抛出异常。
     */
    private void retryNow(List<CertificateStatus> statuses) {
        List<CertificateStatus> failed = statuses.stream().filter(status -> status.getLastError() != null).toList();
        if (failed.isEmpty()) {
            throw DomainException.conflict(ErrorCode.NO_FAILED_CERTIFICATE, "没有失败的证书,不用重试", Map.of());
        }
        List<String> domains = failed.stream().map(CertificateStatus::getDomain).toList();
        if (certificates.retryFailed(domains, Instant.now().minus(RenewalPolicy.MIN_RETRY_INTERVAL)) == 0) {
            Instant retryAt = failed.stream().map(CertificateStatus::getLastAttemptAt).filter(Objects::nonNull)
                    .min(Comparator.naturalOrder()).orElseGet(Instant::now).plus(RenewalPolicy.MIN_RETRY_INTERVAL);
            throw DomainException.conflict(ErrorCode.RETRY_COOLDOWN,
                    "距离上次尝试不到 " + RenewalPolicy.MIN_RETRY_INTERVAL.toMinutes() + " 分钟,可以在 " + retryAt + " 之后重试",
                    Map.of("retryAt", retryAt));
        }
        log.info("已安排重新申请失败的证书,共 {} 个域名", domains.size());
    }
}
