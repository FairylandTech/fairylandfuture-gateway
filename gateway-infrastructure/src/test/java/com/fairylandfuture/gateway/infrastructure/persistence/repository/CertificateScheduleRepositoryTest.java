package com.fairylandfuture.gateway.infrastructure.persistence.repository;

import com.fairylandfuture.gateway.common.enums.CertificateState;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.CertificateStatus;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.IssuedCertificate;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.RenewalCandidate;
import com.fairylandfuture.gateway.infrastructure.InfrastructureTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.assertj.core.api.Assertions.within;

/**
 * 什么时候申请哪些域名的证书,以及失败和等待的记录。挑选的条件都写在 SQL 里。
 */
class CertificateScheduleRepositoryTest extends InfrastructureTest {

    private static final String DOMAIN = "a.example.com";
    private static final String OTHER = "acme://production";

    private long web;

    private static Instant in(Duration duration) {
        // Postgres 只保存到微秒
        return Instant.now().plus(duration).truncatedTo(ChronoUnit.MICROS);
    }

    @BeforeEach
    void createUpstream() {
        web = upstream("web", "web:80");
    }

    @Test
    void createsOneRecordForEachBoundAndAdminDomain() {
        site(DOMAIN, "/", web);

        certificates.createMissing("admin.example.com");
        certificates.markAttempt(DOMAIN, in(Duration.ofHours(1)));
        certificates.createMissing("admin.example.com");

        assertThat(jdbc.sql("select concat_ws(' ', domain, site_domain) from certificates order by domain")
                .query(String.class).list()).containsExactly(DOMAIN + " " + DOMAIN, "admin.example.com");
        assertThat(status(DOMAIN).getLastAttemptAt()).as("已有的记录不重建").isNotNull();
        assertThat(status("admin.example.com")).satisfies(status -> {
            assertThat(status.getState()).isEqualTo(CertificateState.PENDING);
            assertThat(status.getNextAttemptAt()).isBeforeOrEqualTo(Instant.now());
            assertThat(status.getLastError()).isNull();
            assertThat(status.isWaitingDns()).isFalse();
        });
    }

    @Test
    void listsStatusesOfOneSiteInTheOrderOfItsDomains() {
        long id = site("站点", ADMIN, List.of("b.example.com", DOMAIN), proxy("/", web));
        site("other.example.com", "/", web);

        assertThat(certificates.findStatuses(id)).as("还没有建立记录的域名也列出")
                .extracting(CertificateStatus::getDomain, CertificateStatus::getNextAttemptAt,
                        CertificateStatus::isWaitingDns)
                .containsExactly(tuple("b.example.com", null, false),
                        tuple(DOMAIN, null, false));
        certificate(DOMAIN, in(Duration.ofDays(60)));
        assertThat(certificates.findStatuses(id)).extracting(CertificateStatus::getState)
                .containsExactly(CertificateState.PENDING, CertificateState.ACTIVE);
        assertThat(certificates.findStatuses(id + 100)).isEmpty();
        assertThat(certificates.findStatus("missing.example.com")).isEmpty();
    }

    /**
     * 后台任务运行时,另一个请求正在移除域名,还没有提交。
     */
    @Test
    void removingDomainInProgressDoesNotInterruptOthers() throws Exception {
        site("站点", ADMIN, List.of(DOMAIN, "b.example.com"), proxy("/", web));
        try (var pool = Executors.newSingleThreadExecutor()) {
            transaction.executeWithoutResult(status -> {
                jdbc.sql("delete from site_domains where domain = ?").param(DOMAIN).update();
                assertThat(pool.submit(() -> certificates.createMissing(null))).succeedsWithin(Duration.ofSeconds(5));
            });
        }
        assertThat(jdbc.sql("select domain from certificates").query(String.class).list())
                .containsExactly("b.example.com");
    }

    @Test
    void removesOnlyCertificatesOfFormerAdminDomains() {
        site(DOMAIN, "/", web);
        certificates.createMissing("old-admin.example.com");
        certificates.createMissing("admin.example.com");

        certificates.removeFormerAdminDomains("admin.example.com");
        assertThat(domains()).containsExactlyInAnyOrder(DOMAIN, "admin.example.com");

        certificates.removeFormerAdminDomains(null);
        assertThat(domains()).containsExactly(DOMAIN);
    }

    @Test
    void deletingSitesKeepsTheAdminCertificate() {
        long id = site(DOMAIN, "/", web);
        certificates.createMissing("admin.example.com");

        sites.remove(id);

        assertThat(domains()).containsExactly("admin.example.com");
    }

    @Test
    void selectsDomainsWhoseNextAttemptHasArrived() {
        site("站点", ADMIN, List.of("new.example.com", "later.example.com", "renew.example.com",
                "earlier.example.com"), proxy("/", web));
        certificate("later.example.com", in(Duration.ofDays(60)));
        certificate("renew.example.com", in(Duration.ofDays(20)));
        jdbc.sql("update certificates set next_attempt_at = now() - interval '1 day' where domain = 'earlier.example.com'")
                .update();

        assertThat(certificates.findDue(DIRECTORY, in(Duration.ofMinutes(-15)))).as("按下次申请时间排列")
                .containsExactly("renew.example.com", "earlier.example.com", "new.example.com");
    }

    /**
     * 更换证书机构后不等下次时间,但 15 分钟内申请过的要等,否则申请途中重启后会马上再申请。
     */
    @Test
    void selectsCertificatesOfAnotherAuthorityUnlessAttemptedRecently() {
        site(DOMAIN, "/", web);
        certificate(DOMAIN, in(Duration.ofDays(60)));
        Instant cooldown = in(Duration.ofMinutes(-15));
        assertThat(certificates.findDue(DIRECTORY, cooldown)).isEmpty();
        assertThat(certificates.findDue(OTHER, cooldown)).as("从没申请过").containsExactly(DOMAIN);

        assertThat(certificates.markAttempt(DOMAIN, in(Duration.ofMinutes(15)))).isTrue();
        assertThat(certificates.findDue(OTHER, cooldown)).isEmpty();

        jdbc.sql("update certificates set last_attempt_at = now() - interval '16 minutes'").update();
        assertThat(certificates.findDue(OTHER, cooldown)).containsExactly(DOMAIN);

        certificates.saveFailure(DOMAIN, "验证失败", in(Duration.ofHours(1)));
        assertThat(certificates.findDue(OTHER, cooldown)).as("失败过的按退避时间").isEmpty();
    }

    @Test
    void findsChainOnlyOfTheGivenAuthority() {
        site(DOMAIN, "/", web);
        certificates.createMissing(null);
        assertThat(certificates.findChain(DOMAIN, DIRECTORY)).isEmpty();

        certificate(DOMAIN, in(Duration.ofDays(60)));

        assertThat(certificates.findChain(DOMAIN, DIRECTORY)).contains("CHAIN " + DOMAIN + "\n");
        assertThat(certificates.findChain(DOMAIN, OTHER)).isEmpty();
    }

    @Test
    void markingAttemptPostponesTheNextOne() {
        site(DOMAIN, "/", web);
        certificates.createMissing(null);
        certificates.saveFailure(DOMAIN, "验证失败", Instant.now());
        Instant next = in(Duration.ofMinutes(15));

        assertThat(certificates.markAttempt(DOMAIN, next)).isTrue();

        assertThat(status(DOMAIN)).satisfies(status -> {
            assertThat(status.getNextAttemptAt()).isEqualTo(next);
            assertThat(status.getLastAttemptAt()).isCloseTo(Instant.now(), within(1, ChronoUnit.MINUTES));
            assertThat(status.getLastError()).as("重试期间仍然显示上次的原因").isEqualTo("验证失败");
        });
        assertThat(certificates.findDue(DIRECTORY, Instant.now())).isEmpty();
        assertThat(certificates.markAttempt("removed.example.com", next)).isFalse();
    }

    @Test
    void attemptingAfterWaitingForDnsClearsTheDnsProblem() {
        site(DOMAIN, "/", web);
        certificates.createMissing(null);
        certificates.saveWaitingForDns(DOMAIN, "没有解析记录", in(Duration.ofMinutes(5)));

        certificates.markAttempt(DOMAIN, in(Duration.ofMinutes(15)));

        assertThat(status(DOMAIN).isWaitingDns()).isFalse();
        assertThat(status(DOMAIN).getLastError()).isNull();
    }

    @Test
    void countsConsecutiveFailuresUntilKongAcceptsTheCertificate() {
        site("站点", ADMIN, List.of(DOMAIN, "good.example.com"), proxy("/", web));
        certificates.createMissing(null);
        Instant next = in(Duration.ofHours(1));

        certificates.saveFailure(DOMAIN, "第一次", in(Duration.ofMinutes(15)));
        certificates.saveFailure(DOMAIN, "第二次", next);

        assertThat(certificates.countFailures(DOMAIN)).isEqualTo(2);
        assertThat(status(DOMAIN)).satisfies(status -> {
            assertThat(status.getState()).isEqualTo(CertificateState.FAILED);
            assertThat(status.getLastError()).isEqualTo("第二次");
            assertThat(status.getNextAttemptAt()).isEqualTo(next);
        });
        assertThat(certificates.countFailures("good.example.com")).isZero();
        assertThat(status("good.example.com").getLastError()).isNull();
        assertThat(certificates.countFailures("missing.example.com")).isZero();

        certificate(DOMAIN, in(Duration.ofDays(60)));
        assertThat(certificates.countFailures(DOMAIN)).as("签好了,但 Kong 还可能拒绝").isEqualTo(2);
        assertThat(status(DOMAIN).getLastError()).isNull();

        certificates.confirmAll();
        assertThat(certificates.countFailures(DOMAIN)).isZero();
    }

    @Test
    void failedRenewalKeepsTheCertificate() {
        site(DOMAIN, "/", web);
        certificate(DOMAIN, in(Duration.ofDays(20)));
        certificates.confirmAll();

        certificates.saveFailure(DOMAIN, "验证失败", in(Duration.ofMinutes(15)));

        assertThat(status(DOMAIN).getState()).isEqualTo(CertificateState.ACTIVE);
        assertThat(status(DOMAIN).getLastError()).isEqualTo("验证失败");
        assertThat(certificates.findAll()).extracting(IssuedCertificate::getDomain).containsExactly(DOMAIN);
    }

    @Test
    void waitingForDnsIsNotCountedAsFailure() {
        site(DOMAIN, "/", web);
        certificates.createMissing(null);
        Instant next = in(Duration.ofMinutes(5));

        certificates.saveWaitingForDns(DOMAIN, "解析到 198.51.100.9", next);

        assertThat(certificates.countFailures(DOMAIN)).isZero();
        assertThat(status(DOMAIN)).satisfies(status -> {
            assertThat(status.getState()).isEqualTo(CertificateState.PENDING);
            assertThat(status.isWaitingDns()).isTrue();
            assertThat(status.getLastError()).isEqualTo("解析到 198.51.100.9");
            assertThat(status.getNextAttemptAt()).isEqualTo(next);
            assertThat(status.getLastAttemptAt()).as("没有向证书机构申请").isNull();
        });
    }

    /**
     * 只处理点名的、有错误的。刚申请过的要等冷却,等待解析的不用。
     */
    @Test
    void retriesOnlyNamedFailuresThatHaveCooledDown() {
        List<String> names = List.of("cooled.example.com", "recent.example.com", "waiting.example.com",
                "fine.example.com", "unlisted.example.com");
        site("站点", ADMIN, names, proxy("/", web));
        certificates.createMissing(null);
        Instant later = in(Duration.ofHours(1));
        for (String name : names) {
            certificates.markAttempt(name, later);
        }
        certificates.saveFailure("cooled.example.com", "失败", later);
        certificates.saveFailure("recent.example.com", "失败", later);
        certificates.saveFailure("unlisted.example.com", "失败", later);
        certificates.saveWaitingForDns("waiting.example.com", "没有解析记录", later);
        jdbc.sql("""
                update certificates set last_attempt_at = now() - interval '16 minutes'
                where domain in ('cooled.example.com', 'fine.example.com', 'unlisted.example.com')""").update();

        int retried = certificates.retryFailed(names.subList(0, 4), in(Duration.ofMinutes(-15)));

        assertThat(retried).isEqualTo(2);
        assertThat(certificates.findDue(DIRECTORY, Instant.now()))
                .containsExactlyInAnyOrder("cooled.example.com", "waiting.example.com");
    }

    @Test
    void findsCertificatesToAskForRenewalTime() {
        site("站点", ADMIN, List.of("old.example.com", "older.example.com", "failed.example.com",
                "fresh.example.com", "none.example.com"), proxy("/", web));
        for (String name : List.of("old.example.com", "older.example.com", "failed.example.com", "fresh.example.com")) {
            certificate(name, in(Duration.ofDays(60)));
        }
        jdbc.sql("update certificates set renewal_checked_at = now() - interval '13 hours' where domain <> 'fresh.example.com'")
                .update();
        jdbc.sql("update certificates set renewal_checked_at = now() - interval '20 hours' where domain = 'older.example.com'")
                .update();
        certificates.saveFailure("failed.example.com", "失败", in(Duration.ofHours(1)));
        Instant checkedBefore = in(Duration.ofHours(-12));

        assertThat(certificates.findRenewalCandidates(DIRECTORY, checkedBefore))
                .extracting(RenewalCandidate::getDomain, RenewalCandidate::getChain)
                .containsExactly(tuple("older.example.com", "CHAIN older.example.com\n"),
                        tuple("old.example.com", "CHAIN old.example.com\n"));
        assertThat(certificates.findRenewalCandidates(OTHER, checkedBefore)).isEmpty();
    }

    @Test
    void savingRenewalCheckMovesTheRenewalOnlyWhenGiven() {
        site(DOMAIN, "/", web);
        certificate(DOMAIN, in(Duration.ofDays(60)));
        jdbc.sql("update certificates set renewal_checked_at = now() - interval '13 hours'").update();
        Instant planned = status(DOMAIN).getNextAttemptAt();

        certificates.saveRenewalCheck(DOMAIN, null);

        assertThat(status(DOMAIN).getNextAttemptAt()).isEqualTo(planned);
        assertThat(certificates.findRenewalCandidates(DIRECTORY, in(Duration.ofHours(-12)))).isEmpty();

        Instant earlier = in(Duration.ofHours(-1));
        certificates.saveRenewalCheck(DOMAIN, earlier);
        assertThat(status(DOMAIN).getNextAttemptAt()).isEqualTo(earlier);
        assertThat(certificates.findDue(DIRECTORY, Instant.now())).containsExactly(DOMAIN);
    }

    private CertificateStatus status(String domain) {
        return certificates.findStatus(domain).orElseThrow();
    }

    private List<String> domains() {
        return jdbc.sql("select domain from certificates").query(String.class).list();
    }
}
