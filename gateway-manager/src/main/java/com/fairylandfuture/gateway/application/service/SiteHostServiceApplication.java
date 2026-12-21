package com.fairylandfuture.gateway.application.service;

import com.fairylandfuture.gateway.application.contract.result.site.DomainBindResult;
import com.fairylandfuture.gateway.application.contract.result.site.SiteResult;
import com.fairylandfuture.gateway.application.contract.shared.CurrentUser;
import com.fairylandfuture.gateway.application.port.AuditNotes;
import com.fairylandfuture.gateway.application.publish.ConfigPublisher;
import com.fairylandfuture.gateway.common.enums.DomainBindStatus;
import com.fairylandfuture.gateway.common.enums.ErrorCode;
import com.fairylandfuture.gateway.common.exception.DomainException;
import com.fairylandfuture.gateway.domain.model.site.SiteDomain;
import com.fairylandfuture.gateway.domain.model.site.valueobject.AdminHost;
import com.fairylandfuture.gateway.domain.model.site.valueobject.DomainName;
import com.fairylandfuture.gateway.domain.repository.CertificateRepository;
import com.fairylandfuture.gateway.domain.repository.PluginRepository;
import com.fairylandfuture.gateway.domain.repository.SiteRepository;
import com.fairylandfuture.gateway.domain.service.CertificateRetention;
import com.fairylandfuture.gateway.domain.service.DomainQuota;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 单独增加、移除和移动站点的域名,不影响站点的其他设置。
 * 所有修改都在 ConfigPublisher 的锁里依次执行,所以并发调用不会互相覆盖。重复调用的结果相同,可以安全重试。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SiteHostServiceApplication {

    private final SiteRepository sites;
    private final PluginRepository plugins;
    private final CertificateRepository certificates;
    private final ConfigPublisher publisher;
    private final AdminHost adminDomain;
    private final DomainQuota quota;
    private final CertificateRetention retention;
    private final AuditNotes audit;

    private static DomainBindResult result(Candidate candidate, DomainBindStatus status, String message) {
        return new DomainBindResult(candidate.input, candidate.domain == null ? null : candidate.domain.getValue(),
                status, message);
    }

    private static boolean hasAdded(List<DomainBindResult> results) {
        return results.stream().anyMatch(result -> result.getStatus() == DomainBindStatus.ADDED);
    }

    /**
     * 逐个添加,结果的顺序与 inputs 相同。不能使用的域名不影响其他域名。超过上限时全部不添加。
     */
    public List<DomainBindResult> add(long siteId, List<String> inputs) {
        List<Candidate> candidates = inputs.stream().map(Candidate::new).toList();
        List<DomainBindResult> results = publisher.change(
                () -> bind(find(siteId), candidates), SiteHostServiceApplication::hasAdded);
        log.info("站点 {} 添加域名:提交 {} 个,新增 {} 个", siteId, results.size(),
                results.stream().filter(result -> result.getStatus() == DomainBindStatus.ADDED).count());
        return results;
    }

    private List<DomainBindResult> bind(SiteDomain site, List<Candidate> candidates) {
        Map<DomainName, Long> used = sites.findSiteIds(
                candidates.stream().filter(candidate -> candidate.domain != null)
                        .map(candidate -> candidate.domain).distinct().toList());
        Set<DomainName> added = new LinkedHashSet<>();
        List<DomainBindResult> results = new ArrayList<>();
        for (Candidate candidate : candidates) {
            DomainName domain = candidate.domain;
            if (domain == null) {
                results.add(result(candidate, DomainBindStatus.INVALID, candidate.problem));
            } else if (added.contains(domain) || site.hasDomain(domain)) {
                results.add(result(candidate, DomainBindStatus.EXISTS, "域名已在本站点"));
            } else if (used.containsKey(domain)) {
                results.add(result(candidate, DomainBindStatus.CONFLICT, "域名已被其他站点占用"));
            } else if (adminDomain.matches(domain)) {
                results.add(result(candidate, DomainBindStatus.CONFLICT, "该域名保留给管理 API"));
            } else {
                added.add(domain);
                results.add(result(candidate, DomainBindStatus.ADDED, null));
            }
        }
        if (!added.isEmpty()) {
            quota.check(site.getDomains().size() + added.size());
            List<DomainName> domains = List.copyOf(added);
            sites.addDomains(site.getId(), domains);
            certificates.reuseRetained(site.getId(), retention.cutoff());
            audit.note("站点 " + site.getName() + ",添加域名 " + DomainName.summarize(domains));
        }
        return results;
    }

    /**
     * 域名不在站点里时不做任何事。可以移除最后一个域名,站点和已发布的文件保留。
     */
    public void remove(long siteId, String input) {
        DomainName domain = DomainName.parse(input);
        boolean removed = publisher.change(() -> {
            SiteDomain site = find(siteId);
            if (!site.hasDomain(domain)) {
                return false;
            }
            certificates.retain(List.of(domain));
            sites.removeDomain(siteId, domain);
            audit.note("站点 " + site.getName() + ",移除域名 " + domain);
            return true;
        }, changed -> changed);
        log.info(removed ? "站点 {} 已移除域名 {}" : "站点 {} 没有域名 {},不用移除", siteId, domain);
    }

    /**
     * 把域名从一个站点移到另一个站点,一次生效,证书一起保留。已经在目标站点里的视为完成。
     * 只要有一个域名不在这两个站点里,就全部不移动。返回目标站点。
     */
    public SiteResult move(CurrentUser caller, long fromSiteId, long toSiteId, List<String> inputs) {
        List<DomainName> domains = inputs.stream().map(DomainName::parse).distinct().toList();
        if (fromSiteId == toSiteId) {
            throw DomainException.invalid("目标站点与当前站点相同");
        }
        SiteDomain target = publisher.change(() -> {
            SiteDomain from = find(fromSiteId);
            // 来源站点由接口层检查,目标站点在请求体里,只能在这里检查。没有权限时与不存在的结果相同
            SiteDomain to = sites.findById(toSiteId)
                    .filter(site -> caller.isAdmin() || site.isOwnedBy(caller.getUserId()))
                    .orElseThrow(() -> DomainException.siteNotFound(toSiteId));
            List<String> missing = domains.stream()
                    .filter(domain -> !from.hasDomain(domain) && !to.hasDomain(domain)).map(DomainName::getValue).toList();
            if (!missing.isEmpty()) {
                throw DomainException.notFound(ErrorCode.DOMAIN_NOT_FOUND,
                        "站点 " + fromSiteId + " 没有这些域名:" + String.join("、", missing), Map.of("domains", missing));
            }
            List<DomainName> moving = domains.stream().filter(from::hasDomain).toList();
            if (moving.isEmpty()) {
                return to;
            }
            quota.check(to.getDomains().size() + moving.size());
            sites.moveDomains(moving, fromSiteId, toSiteId);
            audit.note("从站点 " + from.getName() + " 移到站点 " + to.getName() + ",域名 " + DomainName.summarize(moving));
            return find(toSiteId);
        });
        log.info("已把域名从站点 {} 移到站点 {}:{}", fromSiteId, toSiteId, DomainName.summarize(domains));
        return SiteResult.of(target, plugins.findBySite(target.getId()));
    }

    private SiteDomain find(long id) {
        return sites.findById(id).orElseThrow(() -> DomainException.siteNotFound(id));
    }

    /**
     * 调用方提交的一个域名。格式不正确时 domain 为 null,problem 是原因。
     */
    private static final class Candidate {

        private final String input;
        private final DomainName domain;
        private final String problem;

        private Candidate(String input) {
            this.input = input;
            DomainName parsed = null;
            String reason = null;
            try {
                parsed = DomainName.parse(input);
            } catch (DomainException e) {
                reason = e.getMessage();
            }
            domain = parsed;
            problem = reason;
        }
    }
}
