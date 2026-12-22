package com.fairylandfuture.gateway.application.service;

import com.fairylandfuture.gateway.application.contract.command.CertificateQuery;
import com.fairylandfuture.gateway.application.contract.result.certificate.CertificateResult;
import com.fairylandfuture.gateway.application.contract.result.certificate.SiteCertificateResult;
import com.fairylandfuture.gateway.application.contract.shared.CurrentUser;
import com.fairylandfuture.gateway.application.testkit.FakeCertificateAuthority;
import com.fairylandfuture.gateway.application.testkit.GatewayFixture;
import com.fairylandfuture.gateway.application.testkit.Rows.CertificateRow;
import com.fairylandfuture.gateway.common.enums.CertificateState;
import com.fairylandfuture.gateway.common.enums.ErrorCode;
import com.fairylandfuture.gateway.common.exception.DomainException.Type;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.CertificateFilter;
import com.fairylandfuture.gateway.domain.repository.CertificateRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;

import static com.fairylandfuture.gateway.application.testkit.Commands.proxy;
import static com.fairylandfuture.gateway.application.testkit.Commands.site;
import static com.fairylandfuture.gateway.application.testkit.DomainAssertions.assertRejected;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * 查询证书的状态,以及手动让失败的证书重试。
 */
class CertificateServiceTest {

    private static final String A = "a.example.com";
    private static final String B = "b.example.com";
    private static final String C = "c.example.com";

    private final GatewayFixture gateway = new GatewayFixture();
    private final CertificateApplicationService service = gateway.certificateService;
    private final CertificateIssuer issuer = gateway.certificateIssuer;

    private static Instant in(Duration duration) {
        return Instant.now().plus(duration);
    }

    private static Instant ago(Duration duration) {
        return Instant.now().minus(duration);
    }

    private static CertificateQuery.CertificateQueryBuilder everything() {
        return CertificateQuery.builder().before(Long.MAX_VALUE).limit(100);
    }

    @BeforeEach
    void createBackend() {
        gateway.createUpstream("a", "a:80");
    }

    // ---------- 站点的证书 ----------

    @Test
    void listsCertificatesOfASiteInDomainOrder() {
        gateway.authority.unreachable.add(B);
        createSite(B, A);
        assertThat(service.list(1)).as("还没有开始申请").extracting(CertificateResult::getDomain,
                        CertificateResult::getState, CertificateResult::getNextAttemptAt)
                .containsExactly(tuple(B, CertificateState.PENDING, null), tuple(A, CertificateState.PENDING, null));

        issuer.runOnce();

        assertThat(service.list(1)).satisfiesExactly(
                failed -> {
                    assertThat(failed.getDomain()).isEqualTo(B);
                    assertThat(failed.getState()).isEqualTo(CertificateState.FAILED);
                    assertThat(failed.getExpiresAt()).isNull();
                    assertThat(failed.getLastError()).isEqualTo(FakeCertificateAuthority.UNREACHABLE);
                    assertThat(failed.getNextAttemptAt()).isEqualTo(row(B).nextAttemptAt);
                },
                active -> {
                    assertThat(active.getDomain()).isEqualTo(A);
                    assertThat(active.getState()).isEqualTo(CertificateState.ACTIVE);
                    assertThat(active.getExpiresAt()).isEqualTo(row(A).expiresAt);
                    assertThat(active.getLastError()).isNull();
                    assertThat(active.getNextAttemptAt()).isEqualTo(row(A).nextAttemptAt);
                });
    }

    /**
     * 续期没有成功、证书也过期了的,与从来没有签发成功的要分得开:前者换一张新证书就能恢复。
     */
    @Test
    void expiredCertificateIsNotReportedAsFailed() {
        createSite(A);
        issuer.runOnce();
        row(A).expiresAt = ago(Duration.ofDays(1));
        row(A).lastError = "续期失败";

        assertThat(service.list(1)).singleElement().satisfies(expired -> {
            assertThat(expired.getState()).isEqualTo(CertificateState.EXPIRED);
            assertThat(expired.getLastError()).isEqualTo("续期失败");
        });
    }

    @Test
    void siteWithoutDomainsIsNotAMissingSite() {
        createSite(A);
        gateway.siteHostService.remove(1, A);

        assertThat(service.list(1)).isEmpty();
        assertRejected(() -> service.retry(1), Type.CONFLICT, ErrorCode.NO_FAILED_CERTIFICATE);
        assertRejected(() -> service.list(9), Type.NOT_FOUND, ErrorCode.SITE_NOT_FOUND).withMessageContaining("9");
        assertRejected(() -> service.retry(9), Type.NOT_FOUND, ErrorCode.SITE_NOT_FOUND);
        assertRejected(() -> service.retry(9, A), Type.NOT_FOUND, ErrorCode.SITE_NOT_FOUND);
    }

    // ---------- 手动重试 ----------

    @Test
    void retriesFailedCertificatesAfterTheCooldown() {
        gateway.authority.unreachable.add(A);
        createSite(A);
        issuer.runOnce();
        Instant attempted = row(A).lastAttemptAt;
        Instant waiting = row(A).nextAttemptAt;

        assertRejected(() -> service.retry(1), Type.CONFLICT, ErrorCode.RETRY_COOLDOWN)
                .withMessageContaining("15 分钟")
                .satisfies(e -> assertThat(e.getDetails())
                        .isEqualTo(Map.of("retryAt", attempted.plus(Duration.ofMinutes(15)))));
        assertThat(row(A).nextAttemptAt).as("没有提前").isEqualTo(waiting);

        row(A).lastAttemptAt = ago(Duration.ofMinutes(16));
        gateway.authority.unreachable.clear();
        assertThat(service.retry(1)).singleElement().satisfies(retried -> {
            assertThat(retried.getState()).as("只是安排重试,由后台任务申请").isEqualTo(CertificateState.FAILED);
            assertThat(retried.getNextAttemptAt()).isBeforeOrEqualTo(Instant.now());
        });
        assertThat(gateway.authority.issued()).isEmpty();

        issuer.runOnce();
        assertThat(service.list(1)).singleElement()
                .satisfies(active -> assertThat(active.getState()).isEqualTo(CertificateState.ACTIVE));
        assertRejected(() -> service.retry(1), Type.CONFLICT, ErrorCode.NO_FAILED_CERTIFICATE);
    }

    @Test
    void retriesOneDomainWithItsOwnCooldown() {
        gateway.authority.unreachable.addAll(List.of(B, C));
        createSite(A, B, C);
        issuer.runOnce();
        row(B).lastAttemptAt = ago(Duration.ofMinutes(16));
        Instant waiting = row(C).nextAttemptAt;

        assertRejected(() -> service.retry(1, C), Type.CONFLICT, ErrorCode.RETRY_COOLDOWN)
                .satisfies(e -> assertThat((Instant) e.getDetails().get("retryAt"))
                        .isCloseTo(in(Duration.ofMinutes(15)), within(1, ChronoUnit.MINUTES)));

        gateway.authority.unreachable.clear();
        assertThat(service.retry(1, "B.example.com").getDomain()).as("域名不区分大小写").isEqualTo(B);
        assertThat(row(C).nextAttemptAt).as("不影响其他域名").isEqualTo(waiting);
        issuer.runOnce();
        assertThat(service.list(1)).extracting(CertificateResult::getState).containsExactly(
                CertificateState.ACTIVE, CertificateState.ACTIVE, CertificateState.FAILED);
    }

    /**
     * 重试整个站点时,只要有一个域名可以重试就安排它,其他还在冷却的不动;全部都在冷却时才拒绝。
     */
    @Test
    void siteRetrySkipsDomainsStillCoolingDown() {
        gateway.authority.unreachable.addAll(List.of(B, C));
        createSite(A, B, C);
        issuer.runOnce();
        row(B).lastAttemptAt = ago(Duration.ofMinutes(16));
        Instant renewal = row(A).nextAttemptAt;
        Instant waiting = row(C).nextAttemptAt;

        assertThat(service.retry(1)).hasSize(3);

        assertThat(row(B).nextAttemptAt).isBeforeOrEqualTo(Instant.now());
        assertThat(row(C).nextAttemptAt).as("刚失败的不提前").isEqualTo(waiting);
        assertThat(row(A).nextAttemptAt).as("没有失败的不受影响").isEqualTo(renewal);

        row(B).lastAttemptAt = ago(Duration.ofMinutes(5));
        assertRejected(() -> service.retry(1), Type.CONFLICT, ErrorCode.RETRY_COOLDOWN)
                .satisfies(e -> assertThat(e.getDetails().get("retryAt")).as("最早可以重试的时间")
                        .isEqualTo(row(B).lastAttemptAt.plus(Duration.ofMinutes(15))));
    }

    @Test
    void explainsWhyADomainCannotBeRetried() {
        createSite(A);
        createSite(B);
        assertRejected(() -> service.retry(1, A), Type.CONFLICT, ErrorCode.NO_FAILED_CERTIFICATE);

        issuer.runOnce();

        assertRejected(() -> service.retry(1, A), Type.CONFLICT, ErrorCode.NO_FAILED_CERTIFICATE);
        assertRejected(() -> service.retry(1, B), Type.NOT_FOUND, ErrorCode.DOMAIN_NOT_FOUND).as("属于其他站点")
                .satisfies(e -> assertThat(e.getDetails()).isEqualTo(Map.of("domains", List.of(B))));
        assertRejected(() -> service.retry(1, "not a domain"), Type.INVALID, ErrorCode.DOMAIN_INVALID);
    }

    /**
     * 续期失败时旧证书还在用,状态是 ACTIVE,同样可以手动重试。
     */
    @Test
    void failedRenewalCanBeRetried() {
        createSite(A);
        issuer.runOnce();
        gateway.authority.unreachable.add(A);
        row(A).nextAttemptAt = Instant.now();
        issuer.runOnce();
        row(A).lastAttemptAt = ago(Duration.ofMinutes(16));

        CertificateResult retried = service.retry(1, A);

        assertThat(retried.getState()).isEqualTo(CertificateState.ACTIVE);
        assertThat(retried.getLastError()).contains("Connection refused");
        assertThat(retried.getNextAttemptAt()).isBeforeOrEqualTo(Instant.now());
    }

    // ---------- 跨站点查询 ----------

    @Test
    void searchShowsUsersOnlyTheirOwnCertificates() {
        CurrentUser alice = gateway.createUser("alice");
        CurrentUser bob = gateway.createUser("bob");
        createSite(A);
        gateway.createSite(site("alice.example.com", proxy("/", "a")).name("爱丽丝的站点").owner("alice").build());
        gateway.createSite(site("bob.example.com", proxy("/", "a")).owner("bob").build());
        gateway.authority.unreachable.add("bob.example.com");
        issuer.runOnce();

        assertThat(service.search(gateway.admin, everything().build())).as("管理员看到全部,新绑定的域名在前")
                .extracting(SiteCertificateResult::getDomain, SiteCertificateResult::getOwner,
                        SiteCertificateResult::getState)
                .containsExactly(tuple("bob.example.com", "bob", CertificateState.FAILED),
                        tuple("alice.example.com", "alice", CertificateState.ACTIVE),
                        tuple(A, "admin", CertificateState.ACTIVE));
        assertThat(service.search(alice, everything().build())).singleElement().satisfies(own -> {
            assertThat(own.getId()).as("域名记录的编号,翻页时用").isEqualTo(2);
            assertThat(own.getSiteId()).isEqualTo(2);
            assertThat(own.getSiteName()).isEqualTo("爱丽丝的站点");
            assertThat(own.getOwner()).isEqualTo("alice");
            assertThat(own.getDomain()).isEqualTo("alice.example.com");
            assertThat(own.getExpiresAt()).isEqualTo(row("alice.example.com").expiresAt);
            assertThat(own.getNextAttemptAt()).isEqualTo(row("alice.example.com").nextAttemptAt);
            assertThat(own.getLastError()).isNull();
        });
        assertThat(service.search(alice, everything().keyword("bob").build())).as("别人的域名搜不到").isEmpty();
        assertThat(service.search(alice, everything().attention(true).build())).isEmpty();
        assertThat(service.search(bob, everything().state(CertificateState.FAILED).build()))
                .extracting(SiteCertificateResult::getDomain).containsExactly("bob.example.com");
        assertThat(service.search(gateway.admin, everything().before(3).limit(1).build()))
                .extracting(SiteCertificateResult::getId).containsExactly(2L);
    }

    /**
     * 查询条件交给仓储之前:普通用户限定为自己,关键字去掉空格并转为小写,条数限制在 1 到 500。
     */
    @Test
    void searchNormalizesTheConditions() {
        CertificateRepository repository = mock(CertificateRepository.class);
        CertificateApplicationService searching = new CertificateApplicationService(repository, gateway.challenges,
                gateway.adminHost, gateway.sites, gateway.certificateRetention);
        CurrentUser alice = gateway.createUser("alice");

        searching.search(alice, CertificateQuery.builder().keyword("  Example.COM ").state(CertificateState.FAILED)
                .attention(true).before(7).limit(1000).build());
        searching.search(gateway.admin, CertificateQuery.builder().keyword("  ").before(Long.MAX_VALUE).limit(0)
                .build());

        ArgumentCaptor<CertificateFilter> filters = ArgumentCaptor.forClass(CertificateFilter.class);
        verify(repository, times(2)).findStatuses(filters.capture());
        CertificateFilter own = filters.getAllValues().get(0);
        assertThat(own.getOwnerId()).isEqualTo(alice.getUserId());
        assertThat(own.getKeyword()).isEqualTo("example.com");
        assertThat(own.getState()).isEqualTo(CertificateState.FAILED);
        assertThat(own.isAttention()).isTrue();
        assertThat(own.getBefore()).isEqualTo(7);
        assertThat(own.getLimit()).isEqualTo(500);
        CertificateFilter all = filters.getAllValues().get(1);
        assertThat(all.getOwnerId()).as("管理员不限制所有者").isNull();
        assertThat(all.getKeyword()).as("只有空格等于没有填").isNull();
        assertThat(all.getState()).isNull();
        assertThat(all.isAttention()).isFalse();
        assertThat(all.getLimit()).isEqualTo(1);
    }

    // ---------- 管理域名 ----------

    @Test
    void adminDomainCertificateIsReadAndRetriedOnItsOwn() {
        String admin = "admin.example.com";
        assertThat(service.findAdminDomainStatus()).as("没有设置管理域名").isEmpty();
        assertRejected(service::retryAdminDomain, Type.NOT_FOUND, ErrorCode.NOT_FOUND)
                .withMessageContaining("没有设置管理域名");

        GatewayFixture configured = gateway.restart(settings -> settings.adminDomain(admin));
        CertificateApplicationService withAdminDomain = configured.certificateService;
        assertThat(withAdminDomain.findAdminDomainStatus()).as("还没有开始申请").isEmpty();
        assertRejected(withAdminDomain::retryAdminDomain, Type.CONFLICT, ErrorCode.NO_FAILED_CERTIFICATE);

        createSite(A);
        gateway.authority.unreachable.add(admin);
        configured.certificateIssuer.runOnce();
        assertThat(withAdminDomain.findAdminDomainStatus()).get().satisfies(failed -> {
            assertThat(failed.getDomain()).isEqualTo(admin);
            assertThat(failed.getState()).isEqualTo(CertificateState.FAILED);
        });
        assertRejected(withAdminDomain::retryAdminDomain, Type.CONFLICT, ErrorCode.RETRY_COOLDOWN);
        assertThat(withAdminDomain.search(gateway.admin, everything().build())).as("不属于任何站点,不在列表里")
                .extracting(SiteCertificateResult::getDomain).containsExactly(A);

        row(admin).lastAttemptAt = ago(Duration.ofMinutes(16));
        gateway.authority.unreachable.clear();
        assertThat(withAdminDomain.retryAdminDomain().getNextAttemptAt()).isBeforeOrEqualTo(Instant.now());
        configured.certificateIssuer.runOnce();
        assertThat(withAdminDomain.findAdminDomainStatus()).get()
                .satisfies(active -> assertThat(active.getState()).isEqualTo(CertificateState.ACTIVE));
    }

    // ---------- 域名验证 ----------

    @Test
    void answersChallengesThatAreBeingValidated() {
        gateway.challenges.save("token-1", "token-1.thumbprint");

        assertThat(service.answerChallenge("token-1")).contains("token-1.thumbprint");
        assertThat(service.answerChallenge("token-2")).isEmpty();

        gateway.challenges.remove("token-1");
        assertThat(service.answerChallenge("token-1")).as("验证结束后不再应答").isEmpty();
    }

    private void createSite(String... domains) {
        gateway.createSite(site(domains[0], proxy("/", "a")).domains(List.of(domains)).build());
    }

    private CertificateRow row(String domain) {
        return gateway.database.certificate(domain);
    }
}
