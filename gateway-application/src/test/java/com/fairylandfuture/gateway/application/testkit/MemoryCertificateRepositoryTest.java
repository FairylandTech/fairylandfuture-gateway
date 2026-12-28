package com.fairylandfuture.gateway.application.testkit;

import com.fairylandfuture.gateway.application.testkit.Rows.CertificateRow;
import com.fairylandfuture.gateway.common.enums.CertificateState;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.CertificateFilter;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.CertificateStatus;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.CertificateSummary;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.IssuedCertificate;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.SiteCertificateStatus;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.UnconfirmedCertificate;
import com.fairylandfuture.gateway.domain.model.site.valueobject.DomainName;
import com.fairylandfuture.gateway.domain.repository.CertificateRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static com.fairylandfuture.gateway.application.testkit.Commands.proxy;
import static com.fairylandfuture.gateway.application.testkit.Commands.site;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * 内存里的证书仓储要与 CertificateMapper、RetainedCertificateMapper 的语句结果相同。
 */
class MemoryCertificateRepositoryTest {

    private static final String DIRECTORY = "acme://fake";
    private static final String A = "a.example.com";
    private static final String B = "b.example.com";

    private final GatewayFixture gateway = new GatewayFixture();
    private final CertificateRepository certificates = gateway.certificates;

    private static Instant in(Duration duration) {
        return Instant.now().plus(duration);
    }

    private static Instant ago(Duration duration) {
        return Instant.now().minus(duration);
    }

    @BeforeEach
    void createSiteWithTwoDomains() {
        gateway.createUpstream("web", "web:80");
        gateway.createSite(site(A, proxy("/", "web")).domains(List.of(A, B)).build());
        certificates.createMissing(null);
    }

    private CertificateRow row(String domain) {
        return gateway.database.certificate(domain);
    }

    private IssuedCertificate issue(String domain) {
        IssuedCertificate issued = TestCertificates.issue(domain);
        certificates.saveIssued(issued, DIRECTORY, in(Duration.ofDays(90)), in(Duration.ofDays(60)));
        return issued;
    }

    @Test
    void createsMissingRecordsOnce() {
        certificates.createMissing("admin.example.com");
        certificates.createMissing("admin.example.com");

        assertThat(gateway.database.certificates.rows())
                .extracting(certificate -> certificate.domain + " " + certificate.siteDomain)
                .containsExactly(A + " " + A, B + " " + B, "admin.example.com null");
        assertThat(certificates.findStatuses(1)).extracting(CertificateStatus::getState)
                .containsExactly(CertificateState.PENDING, CertificateState.PENDING);

        certificates.removeFormerAdminDomains("other.example.com");
        assertThat(gateway.database.certificates.size()).as("只删除不属于站点的").isEqualTo(2);
    }

    @Test
    void newCertificateWaitsForKongAndKeepsTheLastAcceptedOne() {
        IssuedCertificate accepted = issue(A);
        assertThat(certificates.findUnconfirmed()).singleElement()
                .satisfies(unconfirmed -> assertThat(unconfirmed.hasPrevious()).as("第一次签发").isFalse());
        certificates.confirmAll();
        assertThat(certificates.findUnconfirmed()).isEmpty();

        issue(A);
        IssuedCertificate latest = issue(A);

        assertThat(certificates.findAll()).singleElement()
                .satisfies(current -> assertThat(current.getChain()).isEqualTo(latest.getChain()));
        assertThat(certificates.findUnconfirmed()).singleElement().extracting(UnconfirmedCertificate::getPrevious)
                .satisfies(previous -> {
                    assertThat(previous.getChain()).as("中间那张也没有被 Kong 接受过").isEqualTo(accepted.getChain());
                    assertThat(previous.getPrivateKey()).isEqualTo(accepted.getPrivateKey());
                });

        certificates.rejectUnconfirmed(A, "Kong 拒绝", in(Duration.ofMinutes(15)));

        assertThat(certificates.findAll()).singleElement()
                .satisfies(current -> assertThat(current.getChain()).isEqualTo(accepted.getChain()));
        assertThat(certificates.countFailures(A)).isEqualTo(1);
        assertThat(row(A).previousChain).isNull();
        assertThat(row(A).unconfirmed).isFalse();
    }

    @Test
    void rejectingTheFirstCertificateLeavesNone() {
        issue(A);

        certificates.rejectUnconfirmed(A, "Kong 拒绝", in(Duration.ofMinutes(15)));
        certificates.rejectUnconfirmed(B, "没有待确认的证书", in(Duration.ofMinutes(15)));

        assertThat(certificates.findAll()).isEmpty();
        assertThat(certificates.findStatus(A).orElseThrow().getState()).isEqualTo(CertificateState.FAILED);
        assertThat(certificates.countFailures(B)).as("没有待确认的证书时不修改").isZero();
    }

    @Test
    void acceptanceByKongClearsFailuresAndWaitingIsNotAFailure() {
        certificates.saveFailure(A, "失败", in(Duration.ofMinutes(15)));
        certificates.saveFailure(A, "又失败", in(Duration.ofHours(1)));
        certificates.saveWaitingForDns(B, "没有解析记录", in(Duration.ofMinutes(5)));
        assertThat(certificates.countFailures(A)).isEqualTo(2);
        assertThat(certificates.countFailures(B)).isZero();
        assertThat(certificates.findStatus(B).orElseThrow().getState()).isEqualTo(CertificateState.PENDING);

        assertThat(certificates.markAttempt(B, in(Duration.ofMinutes(15)))).isTrue();
        assertThat(certificates.markAttempt(A, in(Duration.ofMinutes(15)))).isTrue();
        assertThat(certificates.markAttempt("gone.example.com", in(Duration.ofMinutes(15)))).isFalse();
        assertThat(row(B).lastError).as("开始申请后清除解析情况").isNull();
        assertThat(row(B).waitingDns).isFalse();
        assertThat(row(A).lastError).as("失败的原因保留到签发成功").isEqualTo("又失败");

        issue(A);
        assertThat(certificates.countFailures(A)).as("Kong 还可能拒绝这张证书").isEqualTo(2);
        assertThat(row(A).lastError).isNull();

        certificates.confirmAll();
        assertThat(certificates.countFailures(A)).isZero();
    }

    @Test
    void findsDueCertificates() {
        assertThat(certificates.findDue(DIRECTORY, ago(Duration.ofMinutes(15)))).as("新记录立即申请").containsExactly(A, B);

        issue(A);
        issue(B);
        assertThat(certificates.findDue(DIRECTORY, ago(Duration.ofMinutes(15)))).isEmpty();

        assertThat(certificates.findDue("acme://other", ago(Duration.ofMinutes(15))))
                .as("换了证书机构,没有申请过的立即重新签发").containsExactly(A, B);
        row(A).lastAttemptAt = ago(Duration.ofMinutes(1));
        row(B).lastError = "失败";
        assertThat(certificates.findDue("acme://other", ago(Duration.ofMinutes(15))))
                .as("刚申请过的和失败的等到下次申请时间").isEmpty();

        row(B).nextAttemptAt = ago(Duration.ofSeconds(2));
        row(A).nextAttemptAt = ago(Duration.ofSeconds(1));
        assertThat(certificates.findDue(DIRECTORY, ago(Duration.ofMinutes(15)))).as("先到时间的在前")
                .containsExactly(B, A);
        assertThat(certificates.findChain(A, DIRECTORY)).isPresent();
        assertThat(certificates.findChain(A, "acme://other")).isEmpty();
    }

    @Test
    void retriesOnlyFailedCertificatesAfterTheCooldown() {
        certificates.markAttempt(A, in(Duration.ofMinutes(15)));
        certificates.saveFailure(A, "失败", in(Duration.ofMinutes(15)));
        certificates.saveWaitingForDns(B, "没有解析记录", in(Duration.ofMinutes(5)));

        assertThat(certificates.retryFailed(List.of(A, B), ago(Duration.ofMinutes(15))))
                .as("等待解析的没有冷却时间").isEqualTo(1);
        assertThat(row(B).nextAttemptAt).isBeforeOrEqualTo(Instant.now());
        assertThat(row(A).nextAttemptAt).isAfter(Instant.now());

        row(A).lastAttemptAt = ago(Duration.ofMinutes(16));
        assertThat(certificates.retryFailed(List.of(A), ago(Duration.ofMinutes(15)))).isEqualTo(1);
        issue(A);
        assertThat(certificates.retryFailed(List.of(A), in(Duration.ofMinutes(1)))).as("没有失败").isZero();
    }

    @Test
    void renewalChecksKeepThePlannedTimeUnlessGiven() {
        issue(A);
        Instant planned = row(A).nextAttemptAt;
        assertThat(certificates.findRenewalCandidates(DIRECTORY, in(Duration.ofSeconds(1)))).hasSize(1);
        assertThat(certificates.findRenewalCandidates(DIRECTORY, ago(Duration.ofHours(12)))).as("刚查询过").isEmpty();
        assertThat(certificates.findRenewalCandidates("acme://other", in(Duration.ofSeconds(1)))).isEmpty();

        certificates.saveRenewalCheck(A, null);
        assertThat(row(A).nextAttemptAt).isEqualTo(planned);
        Instant earlier = in(Duration.ofDays(1));
        certificates.saveRenewalCheck(A, earlier);
        assertThat(row(A).nextAttemptAt).isEqualTo(earlier);
    }

    @Test
    void retainsValidCertificatesForTheOwnerAndReusesThemOnce() {
        IssuedCertificate issued = issue(A);
        certificates.confirmAll();
        Instant renewAt = row(A).nextAttemptAt;

        certificates.retain(List.of(DomainName.parse(A), DomainName.parse(B)));
        gateway.sites.removeDomain(1, DomainName.parse(A));
        assertThat(gateway.database.retainedCertificates.rows()).as("没有证书的域名不保留").singleElement()
                .satisfies(retained -> {
                    assertThat(retained.domain).isEqualTo(A);
                    assertThat(retained.ownerId).isEqualTo(1);
                });
        assertThat(gateway.database.certificates.rows()).extracting(certificate -> certificate.domain)
                .containsExactly(B);

        gateway.sites.addDomains(1, List.of(DomainName.parse(A)));
        certificates.reuseRetained(1, in(Duration.ofSeconds(1)));
        assertThat(gateway.database.retainedCertificates.size()).as("移除得太早,不再使用").isEqualTo(1);
        certificates.reuseRetained(1, ago(Duration.ofDays(7)));

        assertThat(gateway.database.retainedCertificates.size()).isZero();
        assertThat(row(A).chain).isEqualTo(issued.getChain());
        assertThat(row(A).nextAttemptAt).isEqualTo(renewAt);
        assertThat(row(A).unconfirmed).as("放回去后等 Kong 确认").isTrue();
    }

    @Test
    void purgesRetainedCertificatesThatAreTooOldOrExpired() {
        issue(A);
        issue(B);
        certificates.retain(List.of(DomainName.parse(A), DomainName.parse(B)));
        assertThat(certificates.purgeRetained(ago(Duration.ofDays(7)))).isZero();

        gateway.database.retainedCertificates.get(1).removedAt = ago(Duration.ofDays(8));
        gateway.database.retainedCertificates.get(2).expiresAt = ago(Duration.ofSeconds(1));

        assertThat(certificates.purgeRetained(ago(Duration.ofDays(7)))).isEqualTo(2);
    }

    @Test
    void summarizesAndFiltersSiteCertificates() {
        gateway.createUser("alice");
        gateway.createSite(site("c.example.com", proxy("/", "web")).owner("alice")
                .domains(List.of("c.example.com", "d.example.com")).build());
        certificates.createMissing("admin.example.com");
        issue(A);
        row(A).lastError = "续期失败";
        issue(B);
        row(B).expiresAt = ago(Duration.ofDays(1));
        certificates.saveFailure("c.example.com", "失败", in(Duration.ofMinutes(15)));
        certificates.saveWaitingForDns("d.example.com", "没有解析记录", in(Duration.ofMinutes(5)));

        CertificateSummary all = certificates.summarize(null);
        assertThat(List.of(all.getActive(), all.getPending(), all.getFailed(), all.getExpired(),
                all.getRenewalFailing(), all.getWaitingDns())).as("不包含管理域名的证书")
                .containsExactly(1L, 1L, 1L, 1L, 1L, 1L);
        assertThat(certificates.summarize(2L).getTotal()).isEqualTo(2);

        assertThat(search(CertificateFilter.builder())).as("新绑定的域名在前")
                .containsExactly("4 d.example.com", "3 c.example.com", "2 b.example.com", "1 a.example.com");
        assertThat(search(CertificateFilter.builder().attention(true)))
                .containsExactly("4 d.example.com", "3 c.example.com", "2 b.example.com", "1 a.example.com");
        assertThat(search(CertificateFilter.builder().state(CertificateState.PENDING)))
                .containsExactly("4 d.example.com");
        assertThat(search(CertificateFilter.builder().ownerId(2L).keyword("c.ex"))).containsExactly("3 c.example.com");
        assertThat(certificates.findStatuses(CertificateFilter.builder().before(4).limit(2).build()))
                .extracting(SiteCertificateStatus::getId).containsExactly(3L, 2L);
    }

    private List<String> search(CertificateFilter.CertificateFilterBuilder filter) {
        return certificates.findStatuses(filter.before(Long.MAX_VALUE).limit(10).build()).stream()
                .map(found -> found.getId() + " " + found.getStatus().getDomain()).toList();
    }
}
