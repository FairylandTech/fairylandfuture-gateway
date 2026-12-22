package com.fairylandfuture.gateway.application.testkit;

import com.fairylandfuture.gateway.application.testkit.Rows.CertificateRow;
import com.fairylandfuture.gateway.application.testkit.Rows.RetainedCertificateRow;
import com.fairylandfuture.gateway.application.testkit.Rows.SiteDomainRow;
import com.fairylandfuture.gateway.application.testkit.Rows.SiteRow;
import com.fairylandfuture.gateway.common.enums.CertificateState;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.CertificateFilter;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.CertificateStatus;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.CertificateSummary;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.IssuedCertificate;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.RenewalCandidate;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.SiteCertificateStatus;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.UnconfirmedCertificate;
import com.fairylandfuture.gateway.domain.model.site.valueobject.DomainName;
import com.fairylandfuture.gateway.domain.repository.CertificateRepository;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * 每个方法与 CertificateMapper、RetainedCertificateMapper 里对应的语句逐条相同。now() 取调用时的时间。
 */
final class MemoryCertificateRepository implements CertificateRepository {

    private final MemoryDatabase database;

    MemoryCertificateRepository(MemoryDatabase database) {
        this.database = database;
    }

    /**
     * 还没有建立记录的域名 row 为 null。
     */
    private static CertificateStatus toStatus(String domain, CertificateRow row) {
        return row == null ? new CertificateStatus(domain, null, null, null, null, false)
                : new CertificateStatus(domain, row.expiresAt, row.nextAttemptAt, row.lastError, row.lastAttemptAt,
                row.waitingDns);
    }

    @Override
    public List<IssuedCertificate> findAll() {
        return database.certificates.stream().filter(row -> row.chain != null)
                .sorted(Comparator.comparing(row -> row.domain))
                .map(row -> new IssuedCertificate(row.domain, row.chain, row.privateKey)).toList();
    }

    @Override
    public Optional<CertificateStatus> findStatus(String domain) {
        return find(domain).map(row -> toStatus(domain, row));
    }

    @Override
    public List<CertificateStatus> findStatuses(long siteId) {
        return database.domainsOf(siteId).stream()
                .map(domain -> toStatus(domain.domain, find(domain.domain).orElse(null))).toList();
    }

    @Override
    public List<SiteCertificateStatus> findStatuses(CertificateFilter filter) {
        Instant now = database.now();
        return siteCertificates(filter.getOwnerId())
                .filter(entry -> entry.domain.id < filter.getBefore())
                .filter(entry -> filter.getState() == null || filter.getState() == entry.status.getState())
                .filter(entry -> !filter.isAttention() || entry.status.getLastError() != null
                        || entry.status.getExpiresAt() != null && !entry.status.getExpiresAt().isAfter(now))
                .filter(entry -> filter.getKeyword() == null || entry.domain.domain.contains(filter.getKeyword()))
                .sorted(Comparator.comparingLong((SiteCertificate entry) -> entry.domain.id).reversed())
                .limit(filter.getLimit())
                .map(entry -> new SiteCertificateStatus(entry.domain.id, entry.site.id, entry.site.name,
                        database.users.get(entry.site.ownerId).name, entry.status))
                .toList();
    }

    @Override
    public CertificateSummary summarize(Long ownerId) {
        List<CertificateStatus> statuses = siteCertificates(ownerId).map(entry -> entry.status).toList();
        return new CertificateSummary(
                count(statuses, CertificateState.ACTIVE, status -> true),
                count(statuses, CertificateState.PENDING, status -> true),
                count(statuses, CertificateState.FAILED, status -> true),
                count(statuses, CertificateState.EXPIRED, status -> true),
                count(statuses, CertificateState.ACTIVE, status -> status.getLastError() != null),
                count(statuses, CertificateState.PENDING, CertificateStatus::isWaitingDns));
    }

    private static long count(List<CertificateStatus> statuses, CertificateState state,
                              Predicate<CertificateStatus> condition) {
        return statuses.stream().filter(status -> status.getState() == state).filter(condition).count();
    }

    /**
     * 站点的域名和它的证书,从域名出发,所以不包含管理域名的证书。ownerId 为 null 时是全部站点。
     */
    private Stream<SiteCertificate> siteCertificates(Long ownerId) {
        return database.siteDomains.stream()
                .map(domain -> new SiteCertificate(domain, database.sites.get(domain.siteId),
                        toStatus(domain.domain, find(domain.domain).orElse(null))))
                .filter(entry -> ownerId == null || entry.site.ownerId == ownerId);
    }

    @Override
    public void createMissing(String adminDomain) {
        // 站点的域名由一条语句写入,下次申请的时间相同,findDue 按域名排序
        Instant now = database.now();
        for (SiteDomainRow domain : database.siteDomains.rows()) {
            if (find(domain.domain).isEmpty()) {
                insert(domain.domain, domain.domain, row -> row.nextAttemptAt = now);
            }
        }
        if (adminDomain == null) {
            return;
        }
        if (find(adminDomain).isPresent()) {
            database.certificates.nextId(); // on conflict do nothing 也会用掉一个编号
        } else {
            insert(adminDomain, null, row -> {
            });
        }
    }

    @Override
    public void removeFormerAdminDomains(String adminDomain) {
        database.certificates.delete(row -> row.siteDomain == null && !row.domain.equals(adminDomain));
    }

    @Override
    public List<String> findDue(String directory, Instant attemptedBefore) {
        Instant now = database.now();
        return database.certificates.stream()
                .filter(row -> !row.nextAttemptAt.isAfter(now)
                        || row.directory != null && !row.directory.equals(directory) && row.lastError == null
                        && (row.lastAttemptAt == null || !row.lastAttemptAt.isAfter(attemptedBefore)))
                .sorted(Comparator.comparing((CertificateRow row) -> row.nextAttemptAt)
                        .thenComparing(row -> row.domain))
                .map(row -> row.domain).toList();
    }

    @Override
    public Optional<String> findChain(String domain, String directory) {
        return find(domain).filter(row -> directory.equals(row.directory)).map(row -> row.chain);
    }

    @Override
    public boolean markAttempt(String domain, Instant nextAttempt) {
        return update(domain, row -> {
            row.lastAttemptAt = database.now();
            row.nextAttemptAt = nextAttempt;
            // 等待解析时的 last_error 只是解析情况,开始申请后清除
            if (row.waitingDns) {
                row.lastError = null;
            }
            row.waitingDns = false;
        });
    }

    @Override
    public void saveIssued(IssuedCertificate certificate, String directory, Instant expiresAt, Instant renewAt) {
        update(certificate.getDomain(), row -> {
            // 原来的证书也还没确认时,保留更早的那张已经被 Kong 接受的证书
            if (!row.unconfirmed) {
                row.previousDirectory = row.directory;
                row.previousChain = row.chain;
                row.previousPrivateKey = row.privateKey;
                row.previousExpiresAt = row.expiresAt;
            }
            row.unconfirmed = true;
            row.directory = directory;
            row.chain = certificate.getChain();
            row.privateKey = certificate.getPrivateKey();
            row.expiresAt = expiresAt;
            row.lastError = null;
            row.nextAttemptAt = renewAt;
            row.renewalCheckedAt = database.now();
        });
    }

    @Override
    public List<UnconfirmedCertificate> findUnconfirmed() {
        return database.certificates.stream().filter(row -> row.unconfirmed)
                .sorted(Comparator.comparing(row -> row.domain))
                .map(row -> new UnconfirmedCertificate(row.domain, row.previousChain == null ? null
                        : new IssuedCertificate(row.domain, row.previousChain, row.previousPrivateKey)))
                .toList();
    }

    @Override
    public void confirmAll() {
        database.certificates.where(row -> row.unconfirmed)
                .forEach(found -> database.certificates.update(found, row -> {
                    row.unconfirmed = false;
                    clearPrevious(row);
                    row.failures = 0;
                    row.updatedAt = database.now();
                }));
    }

    @Override
    public void rejectUnconfirmed(String domain, String error, Instant nextAttempt) {
        find(domain).filter(row -> row.unconfirmed).ifPresent(found -> database.certificates.update(found, row -> {
            row.directory = row.previousDirectory;
            row.chain = row.previousChain;
            row.privateKey = row.previousPrivateKey;
            row.expiresAt = row.previousExpiresAt;
            row.unconfirmed = false;
            clearPrevious(row);
            row.failures++;
            row.lastError = error;
            row.nextAttemptAt = nextAttempt;
            row.updatedAt = database.now();
        }));
    }

    private static void clearPrevious(CertificateRow row) {
        row.previousDirectory = null;
        row.previousChain = null;
        row.previousPrivateKey = null;
        row.previousExpiresAt = null;
    }

    @Override
    public int countFailures(String domain) {
        return find(domain).map(row -> row.failures).orElse(0);
    }

    @Override
    public void saveFailure(String domain, String error, Instant nextAttempt) {
        update(domain, row -> {
            row.failures++;
            row.lastError = error;
            row.nextAttemptAt = nextAttempt;
        });
    }

    @Override
    public void saveWaitingForDns(String domain, String problem, Instant nextCheck) {
        update(domain, row -> {
            row.waitingDns = true;
            row.lastError = problem;
            row.nextAttemptAt = nextCheck;
        });
    }

    @Override
    public int retryFailed(List<String> domains, Instant lastAttemptBefore) {
        MemoryDatabase.requireNotEmpty(domains, "retryFailed");
        Instant now = database.now();
        List<CertificateRow> retried = database.certificates.where(row -> domains.contains(row.domain)
                && row.lastError != null
                && (row.lastAttemptAt != null && row.lastAttemptAt.isBefore(lastAttemptBefore) || row.waitingDns));
        retried.forEach(row -> {
            row.nextAttemptAt = now;
            row.updatedAt = now;
        });
        return retried.size();
    }

    @Override
    public List<RenewalCandidate> findRenewalCandidates(String directory, Instant checkedBefore) {
        return database.certificates.stream()
                .filter(row -> directory.equals(row.directory) && row.lastError == null
                        && row.renewalCheckedAt != null && row.renewalCheckedAt.isBefore(checkedBefore))
                .sorted(Comparator.comparing(row -> row.renewalCheckedAt))
                .map(row -> new RenewalCandidate(row.domain, row.chain)).toList();
    }

    @Override
    public void saveRenewalCheck(String domain, Instant renewAt) {
        update(domain, row -> {
            row.renewalCheckedAt = database.now();
            if (renewAt != null) {
                row.nextAttemptAt = renewAt;
            }
        });
    }

    @Override
    public void retain(List<DomainName> domains) {
        Set<String> names = domains.stream().map(DomainName::getValue).collect(Collectors.toSet());
        Instant now = database.now();
        for (CertificateRow certificate : database.certificates.rows()) {
            // 只保留还有效的证书;管理域名的证书不属于站点,没有所有者
            Optional<SiteDomainRow> domain = database.siteDomains.find(row -> row.domain.equals(certificate.domain));
            if (!names.contains(certificate.domain) || certificate.expiresAt == null
                    || !certificate.expiresAt.isAfter(now) || domain.isEmpty()) {
                continue;
            }
            long ownerId = database.sites.get(domain.get().siteId).ownerId;
            Optional<RetainedCertificateRow> existing = database.retainedCertificates.find(
                    row -> row.ownerId == ownerId && row.domain.equals(certificate.domain));
            if (existing.isPresent()) {
                database.retainedCertificates.nextId(); // on conflict do update 也会用掉一个编号
                database.retainedCertificates.update(existing.get(), row -> {
                    copy(certificate, row);
                    row.removedAt = now;
                    row.updatedAt = now;
                });
            } else {
                RetainedCertificateRow row = new RetainedCertificateRow();
                row.domain = certificate.domain;
                row.ownerId = ownerId;
                copy(certificate, row);
                row.removedAt = now;
                database.retainedCertificates.insert(row);
            }
        }
    }

    private static void copy(CertificateRow from, RetainedCertificateRow to) {
        to.directory = from.directory;
        to.chain = from.chain;
        to.privateKey = from.privateKey;
        to.expiresAt = from.expiresAt;
        to.nextAttemptAt = from.nextAttemptAt;
        to.renewalCheckedAt = from.renewalCheckedAt;
    }

    @Override
    public void reuseRetained(long siteId, Instant removedAfter) {
        Optional<SiteRow> site = database.sites.find(row -> row.id == siteId);
        if (site.isEmpty()) {
            return;
        }
        Instant now = database.now();
        for (SiteDomainRow domain : database.domainsOf(siteId)) {
            Optional<RetainedCertificateRow> retained = database.retainedCertificates.find(
                    row -> row.ownerId == site.get().ownerId && row.domain.equals(domain.domain)
                            && row.removedAt.isAfter(removedAfter) && row.expiresAt.isAfter(now));
            if (retained.isEmpty() || find(domain.domain).isPresent()) {
                continue;
            }
            RetainedCertificateRow kept = retained.get();
            database.retainedCertificates.delete(row -> row == kept);
            // 保留的证书可能从来没有被 Kong 接受过,放回去后同样待确认
            insert(domain.domain, domain.domain, row -> {
                row.directory = kept.directory;
                row.chain = kept.chain;
                row.privateKey = kept.privateKey;
                row.expiresAt = kept.expiresAt;
                row.nextAttemptAt = kept.nextAttemptAt;
                row.renewalCheckedAt = kept.renewalCheckedAt;
                row.unconfirmed = true;
            });
        }
    }

    @Override
    public int purgeRetained(Instant removedBefore) {
        Instant now = database.now();
        return database.retainedCertificates.delete(
                row -> !row.removedAt.isAfter(removedBefore) || !row.expiresAt.isAfter(now));
    }

    private Optional<CertificateRow> find(String domain) {
        return database.certificates.find(row -> row.domain.equals(domain));
    }

    private void insert(String domain, String siteDomain, Consumer<CertificateRow> values) {
        CertificateRow row = new CertificateRow();
        row.domain = domain;
        row.siteDomain = siteDomain;
        row.nextAttemptAt = database.now();
        values.accept(row);
        database.certificates.insert(row);
    }

    /**
     * 修改一个域名的记录并更新 updated_at,返回记录是否存在。
     */
    private boolean update(String domain, Consumer<CertificateRow> change) {
        Optional<CertificateRow> found = find(domain);
        found.ifPresent(existing -> database.certificates.update(existing, row -> {
            change.accept(row);
            row.updatedAt = database.now();
        }));
        return found.isPresent();
    }

    /**
     * 站点的一个域名、它的站点和证书状态。
     */
    private static final class SiteCertificate {

        private final SiteDomainRow domain;
        private final SiteRow site;
        private final CertificateStatus status;

        private SiteCertificate(SiteDomainRow domain, SiteRow site, CertificateStatus status) {
            this.domain = domain;
            this.site = site;
            this.status = status;
        }
    }
}
