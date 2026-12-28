package com.fairylandfuture.gateway.infrastructure.persistence.repository;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.CertificateFilter;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.CertificateStatus;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.CertificateSummary;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.IssuedCertificate;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.RenewalCandidate;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.SiteCertificateStatus;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.UnconfirmedCertificate;
import com.fairylandfuture.gateway.domain.model.site.valueobject.DomainName;
import com.fairylandfuture.gateway.domain.repository.CertificateRepository;
import com.fairylandfuture.gateway.infrastructure.persistence.dataobject.certificate.CertificateDO;
import com.fairylandfuture.gateway.infrastructure.persistence.dataobject.certificate.CertificateSummaryDO;
import com.fairylandfuture.gateway.infrastructure.persistence.dataobject.certificate.RetainedCertificateDO;
import com.fairylandfuture.gateway.infrastructure.persistence.mapper.CertificateMapper;
import com.fairylandfuture.gateway.infrastructure.persistence.mapper.RetainedCertificateMapper;
import com.fairylandfuture.gateway.infrastructure.shared.SecretCipher;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

@Repository
@RequiredArgsConstructor
class CertificateRepositoryImpl implements CertificateRepository {

    private final CertificateMapper certificates;
    private final RetainedCertificateMapper retained;
    private final SecretCipher cipher;

    private static CertificateStatus toStatus(CertificateDO row) {
        return new CertificateStatus(row.getDomain(), row.getExpiresAt(), row.getNextAttemptAt(), row.getLastError(),
                row.getLastAttemptAt(), Boolean.TRUE.equals(row.getWaitingDns())); // 还没有建立记录时为 null
    }

    @Override
    public List<IssuedCertificate> findAll() {
        return certificates.selectList(Wrappers.<CertificateDO>lambdaQuery()
                        .select(CertificateDO::getDomain, CertificateDO::getChain, CertificateDO::getPrivateKey)
                        .isNotNull(CertificateDO::getChain).orderByAsc(CertificateDO::getDomain)).stream()
                .map(row -> new IssuedCertificate(row.getDomain(), row.getChain(),
                        cipher.decrypt(row.getDomain(), row.getPrivateKey())))
                .toList();
    }

    @Override
    public Optional<CertificateStatus> findStatus(String domain) {
        return findRow(domain).map(CertificateRepositoryImpl::toStatus);
    }

    @Override
    public List<CertificateStatus> findStatuses(long siteId) {
        return certificates.selectStatuses(siteId).stream().map(CertificateRepositoryImpl::toStatus).toList();
    }

    @Override
    public List<SiteCertificateStatus> findStatuses(CertificateFilter filter) {
        String state = filter.getState() == null ? null : filter.getState().name();
        String pattern = filter.getKeyword() == null ? null : LikePatterns.contains(filter.getKeyword());
        return certificates.selectSiteStatuses(filter.getOwnerId(), state, filter.isAttention(), pattern,
                        filter.getBefore(), filter.getLimit()).stream()
                .map(row -> new SiteCertificateStatus(row.getId(), row.getSiteId(), row.getSiteName(),
                        row.getOwnerName(), new CertificateStatus(row.getDomain(), row.getExpiresAt(),
                        row.getNextAttemptAt(), row.getLastError(), row.getLastAttemptAt(),
                        Boolean.TRUE.equals(row.getWaitingDns()))))
                .toList();
    }

    @Override
    public CertificateSummary summarize(Long ownerId) {
        CertificateSummaryDO row = certificates.selectSummary(ownerId);
        return new CertificateSummary(row.getActive(), row.getPending(), row.getFailed(), row.getExpired(),
                row.getRenewalFailing(), row.getWaitingDns());
    }

    @Override
    public void createMissing(String adminDomain) {
        certificates.insertMissing();
        if (adminDomain != null) {
            certificates.insertAdminDomain(adminDomain);
        }
    }

    @Override
    public void removeFormerAdminDomains(String adminDomain) {
        certificates.deleteFormerAdminDomains(adminDomain);
    }

    @Override
    public List<String> findDue(String directory, Instant attemptedBefore) {
        return certificates.selectDue(directory, attemptedBefore);
    }

    @Override
    public Optional<String> findChain(String domain, String directory) {
        return Optional.ofNullable(certificates.selectOne(Wrappers.<CertificateDO>lambdaQuery()
                        .select(CertificateDO::getChain)
                        .eq(CertificateDO::getDomain, domain).eq(CertificateDO::getDirectory, directory)))
                .map(CertificateDO::getChain);
    }

    @Override
    public boolean markAttempt(String domain, Instant nextAttempt) {
        return certificates.markAttempt(domain, nextAttempt) > 0;
    }

    @Override
    public void saveIssued(IssuedCertificate certificate, String directory, Instant expiresAt, Instant renewAt) {
        CertificateDO row = new CertificateDO();
        row.setDomain(certificate.getDomain());
        row.setDirectory(directory);
        row.setChain(certificate.getChain());
        row.setPrivateKey(cipher.encrypt(certificate.getDomain(), certificate.getPrivateKey()));
        row.setExpiresAt(expiresAt);
        row.setNextAttemptAt(renewAt);
        certificates.updateIssued(row);
    }

    @Override
    public List<UnconfirmedCertificate> findUnconfirmed() {
        return certificates.selectList(Wrappers.<CertificateDO>lambdaQuery()
                        .select(CertificateDO::getDomain, CertificateDO::getPreviousChain,
                                CertificateDO::getPreviousPrivateKey)
                        .eq(CertificateDO::getUnconfirmed, true).orderByAsc(CertificateDO::getDomain)).stream()
                .map(row -> new UnconfirmedCertificate(row.getDomain(), row.getPreviousChain() == null ? null
                        : new IssuedCertificate(row.getDomain(), row.getPreviousChain(),
                        cipher.decrypt(row.getDomain(), row.getPreviousPrivateKey()))))
                .toList();
    }

    @Override
    public void confirmAll() {
        certificates.confirmAll();
    }

    @Override
    public void rejectUnconfirmed(String domain, String error, Instant nextAttempt) {
        certificates.rejectUnconfirmed(domain, error, nextAttempt);
    }

    @Override
    public int countFailures(String domain) {
        return findRow(domain).map(CertificateDO::getFailures).orElse(0);
    }

    @Override
    public void saveFailure(String domain, String error, Instant nextAttempt) {
        certificates.updateFailure(domain, error, nextAttempt);
    }

    @Override
    public void saveWaitingForDns(String domain, String problem, Instant nextCheck) {
        certificates.updateWaitingDns(domain, problem, nextCheck);
    }

    @Override
    public int retryFailed(List<String> domains, Instant lastAttemptBefore) {
        return certificates.update(Wrappers.<CertificateDO>lambdaUpdate()
                .setSql("next_attempt_at = now(), updated_at = now()")
                .in(CertificateDO::getDomain, domains)
                .isNotNull(CertificateDO::getLastError)
                .and(row -> row.lt(CertificateDO::getLastAttemptAt, lastAttemptBefore)
                        .or().eq(CertificateDO::getWaitingDns, true)));
    }

    @Override
    public List<RenewalCandidate> findRenewalCandidates(String directory, Instant checkedBefore) {
        return certificates.selectList(Wrappers.<CertificateDO>lambdaQuery()
                        .select(CertificateDO::getDomain, CertificateDO::getChain)
                        .eq(CertificateDO::getDirectory, directory)
                        .isNull(CertificateDO::getLastError)
                        .lt(CertificateDO::getRenewalCheckedAt, checkedBefore)
                        .orderByAsc(CertificateDO::getRenewalCheckedAt)).stream()
                .map(row -> new RenewalCandidate(row.getDomain(), row.getChain())).toList();
    }

    @Override
    public void saveRenewalCheck(String domain, Instant renewAt) {
        certificates.updateRenewalCheck(domain, renewAt);
    }

    @Override
    public void retain(List<DomainName> domains) {
        retained.copyFromCertificates(domains.stream().map(DomainName::getValue).toArray(String[]::new));
    }

    @Override
    public void reuseRetained(long siteId, Instant removedAfter) {
        retained.moveToCertificates(siteId, removedAfter);
    }

    @Override
    public int purgeRetained(Instant removedBefore) {
        return retained.delete(Wrappers.<RetainedCertificateDO>lambdaQuery()
                .le(RetainedCertificateDO::getRemovedAt, removedBefore)
                .or().le(RetainedCertificateDO::getExpiresAt, Instant.now()));
    }

    private Optional<CertificateDO> findRow(String domain) {
        return Optional.ofNullable(certificates.selectOne(
                Wrappers.<CertificateDO>lambdaQuery().eq(CertificateDO::getDomain, domain)));
    }
}
