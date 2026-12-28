package com.fairylandfuture.gateway.application.testkit;

import com.fairylandfuture.gateway.application.contract.command.CertificateQuery;
import com.fairylandfuture.gateway.application.contract.result.overview.OverviewResult;
import com.fairylandfuture.gateway.application.contract.result.release.PublishedRelease;
import com.fairylandfuture.gateway.application.contract.result.search.SearchResult;
import com.fairylandfuture.gateway.application.contract.result.user.CreatedApiKey;
import com.fairylandfuture.gateway.application.contract.shared.CurrentUser;
import com.fairylandfuture.gateway.application.contract.shared.PluginLocation;
import com.fairylandfuture.gateway.application.testkit.FakeProxyServer.Mode;
import com.fairylandfuture.gateway.application.testkit.Rows.CertificateRow;
import com.fairylandfuture.gateway.common.enums.CertificateState;
import com.fairylandfuture.gateway.common.enums.ErrorCode;
import com.fairylandfuture.gateway.common.enums.UserRole;
import com.fairylandfuture.gateway.common.exception.DomainException;
import com.fairylandfuture.gateway.common.exception.DomainException.Type;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.CertificateStatus;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;

import static com.fairylandfuture.gateway.application.testkit.Commands.override;
import static com.fairylandfuture.gateway.application.testkit.Commands.proxy;
import static com.fairylandfuture.gateway.application.testkit.Commands.site;
import static com.fairylandfuture.gateway.application.testkit.Commands.staticFiles;
import static com.fairylandfuture.gateway.application.testkit.DomainAssertions.assertRejected;
import static com.fairylandfuture.gateway.application.testkit.FakeProxyServer.hasChain;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

/**
 * 夹具把服务、内存仓储和各个替身接在一起后,每一类用例都能走通。各个用例的细节由 application.service 包里的测试负责。
 */
class GatewayFixtureTest {

    private static final String DOMAIN = "a.example.com";

    private final GatewayFixture gateway = new GatewayFixture();

    private static ByteArrayInputStream upload(String content) {
        return new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8));
    }

    private void createSite() {
        gateway.createUpstream("web", "web:80");
        gateway.createSite(DOMAIN, "/", "web");
    }

    private CertificateStatus status() {
        return gateway.certificates.findStatus(DOMAIN).orElseThrow();
    }

    // ---------- 证书 ----------

    @Test
    void issuesCertificateAndDeliversIt() {
        createSite();
        assertThat(gateway.certificates.findStatuses(1)).singleElement()
                .satisfies(status -> assertThat(status.getState()).isEqualTo(CertificateState.PENDING));

        gateway.certificateIssuer.runOnce();

        assertThat(status().getState()).isEqualTo(CertificateState.ACTIVE);
        assertThat(status().getNextAttemptAt()).isBetween(gateway.authority.renewalStart, gateway.authority.renewalEnd);
        CertificateRow row = gateway.database.certificate(DOMAIN);
        assertThat(gateway.configuration().getCertificates()).singleElement().satisfies(delivered -> {
            assertThat(delivered.getDomain()).isEqualTo(DOMAIN);
            assertThat(delivered.getChain()).isEqualTo(row.chain);
            assertThat(delivered.getPrivateKey()).isEqualTo(row.privateKey);
        });
        assertThat(row.unconfirmed).as("Kong 已经接受").isFalse();
        assertThat(gateway.authority.issued()).containsExactly(DOMAIN);

        row.nextAttemptAt = Instant.now();
        gateway.certificateIssuer.runOnce();
        assertThat(gateway.authority.issued()).containsExactly(DOMAIN, DOMAIN);
        assertThat(gateway.authority.replaced()).as("续期时带上旧证书").hasSize(1);
    }

    @Test
    void failedIssuanceIsRecordedAndRetriedLater() {
        createSite();
        gateway.authority.unreachable.add(DOMAIN);

        gateway.certificateIssuer.runOnce();

        assertThat(status().getState()).isEqualTo(CertificateState.FAILED);
        assertThat(status().getLastError()).isEqualTo(FakeCertificateAuthority.UNREACHABLE);
        assertThat(status().getNextAttemptAt())
                .isCloseTo(Instant.now().plus(Duration.ofMinutes(15)), within(1, ChronoUnit.MINUTES));
        assertRejected(() -> gateway.certificateService.retry(1), Type.CONFLICT, ErrorCode.RETRY_COOLDOWN);

        gateway.database.certificate(DOMAIN).lastAttemptAt = Instant.now().minus(Duration.ofMinutes(16));
        gateway.authority.unreachable.clear();
        gateway.certificateService.retry(1);
        gateway.certificateIssuer.runOnce();
        assertThat(status().getState()).isEqualTo(CertificateState.ACTIVE);
    }

    @Test
    void certificateSavedWhileKongIsDownIsDroppedWhenKongRejectsIt() {
        createSite();
        gateway.proxy.mode = Mode.UNAVAILABLE;
        gateway.certificateIssuer.runOnce();
        assertThat(status().getState()).as("Kong 没有响应时证书照常保存").isEqualTo(CertificateState.ACTIVE);
        assertThat(gateway.database.certificate(DOMAIN).unconfirmed).isTrue();
        gateway.proxy.mode = Mode.ACCEPT;
        gateway.proxy.rejectIf = hasChain(gateway.database.certificate(DOMAIN).chain);

        gateway.reconcile();

        assertThat(status().getState()).isEqualTo(CertificateState.FAILED);
        assertThat(status().getLastError()).contains("Kong 拒绝", FakeProxyServer.REJECTION);
        assertThat(gateway.configuration().getCertificates()).isEmpty();
    }

    @Test
    void waitsForDnsWhenPublicIpsAreSet() {
        GatewayFixture checking = new GatewayFixture(settings -> settings.publicIps("203.0.113.5"));
        checking.createUpstream("web", "web:80");
        checking.createSite(site("ready.example.com", proxy("/", "web"))
                .domains(List.of("ready.example.com", "wrong.example.com", "none.example.com")).build());
        checking.resolver.resolvesTo("ready.example.com", "203.0.113.5");
        checking.resolver.resolvesTo("wrong.example.com", "198.51.100.9");

        checking.certificateIssuer.runOnce();

        assertThat(checking.authority.issued()).containsExactly("ready.example.com");
        assertThat(checking.certificates.findStatuses(1)).extracting(CertificateStatus::isWaitingDns)
                .containsExactly(false, true, true);
        assertThat(checking.resolver.queries())
                .containsExactlyInAnyOrder("ready.example.com", "wrong.example.com", "none.example.com");
    }

    @Test
    void removedDomainKeepsItsCertificateForTheOwner() {
        createSite();
        gateway.siteHostService.add(1, List.of("b.example.com"));
        gateway.certificateIssuer.runOnce();
        String chain = gateway.database.certificate(DOMAIN).chain;

        gateway.siteHostService.remove(1, DOMAIN);
        assertThat(gateway.database.retainedCertificates.rows()).singleElement()
                .satisfies(retained -> assertThat(retained.chain).isEqualTo(chain));
        assertThat(gateway.configuration().getCertificates()).hasSize(1);

        gateway.siteHostService.add(1, List.of(DOMAIN));
        assertThat(gateway.database.retainedCertificates.size()).isZero();
        assertThat(gateway.database.certificate(DOMAIN).chain).isEqualTo(chain);
        assertThat(gateway.configuration().getCertificates()).as("重新绑定后立即使用").hasSize(2);
        assertThat(gateway.authority.issued()).hasSize(2);
    }

    @Test
    void listsCertificatesAcrossSites() {
        createSite();
        CurrentUser alice = gateway.createUser("alice");
        gateway.createSite(site("b.example.com", proxy("/", "web")).owner("alice").build());
        gateway.certificateIssuer.runOnce();
        gateway.database.certificate("b.example.com").expiresAt = Instant.now().minus(Duration.ofDays(1));
        CertificateQuery all = CertificateQuery.builder().before(Long.MAX_VALUE).limit(10).build();

        assertThat(gateway.certificateService.search(gateway.admin, all))
                .extracting(found -> found.getDomain() + " " + found.getState() + " " + found.getOwner())
                .containsExactly("b.example.com EXPIRED alice", "a.example.com ACTIVE admin");
        assertThat(gateway.certificateService.search(alice, all)).hasSize(1);
        OverviewResult overview = gateway.overviewService.overview(gateway.admin);
        assertThat(overview.getSites()).isEqualTo(2);
        assertThat(overview.getCertificates().getActive()).isEqualTo(1);
        assertThat(overview.getCertificates().getExpired()).isEqualTo(1);
    }

    // ---------- 发布版本 ----------

    @Test
    void publishesAndSwitchesReleases() throws IOException {
        gateway.createSite(site("www.example.com", staticFiles("/")).build());

        PublishedRelease first = gateway.releaseService.publish(1, upload("v1"));
        PublishedRelease again = gateway.releaseService.publish(1, upload("v1"));
        gateway.releaseService.publish(1, upload("v2"));

        assertThat(first.isCreated()).isTrue();
        assertThat(first.getRelease().getSize()).isEqualTo(2);
        assertThat(again.isCreated()).as("内容相同,没有新建版本").isFalse();
        assertThat(gateway.storage.active(1)).isEqualTo(2);
        assertThat(new String(gateway.storage.served(1), StandardCharsets.UTF_8)).isEqualTo("v2");
        assertThat(gateway.storage.openStaged()).isZero();

        gateway.releaseService.activate(1, 1);
        assertThat(gateway.storage.active(1)).isEqualTo(1);
        assertThat(gateway.sites.findById(1).orElseThrow().getCurrentRelease()).isEqualTo(1);

        gateway.storage.deleteRelease(1, 2);
        assertThatThrownBy(() -> gateway.releaseService.activate(1, 2)).hasMessageContaining("切换站点 1 的版本失败");
        assertThat(gateway.sites.findById(1).orElseThrow().getCurrentRelease()).as("文件不在了,切换回滚").isEqualTo(1);
        assertThat(gateway.storage.active(1)).isEqualTo(1);
    }

    @Test
    void keepsTheConfiguredNumberOfReleases() throws IOException {
        GatewayFixture keepingTwo = new GatewayFixture(settings -> settings.releaseKeep(2));
        keepingTwo.createSite(site("www.example.com", staticFiles("/")).build());

        for (int i = 1; i <= 4; i++) {
            keepingTwo.releaseService.publish(1, upload("v" + i));
        }

        assertThat(keepingTwo.releases.findAll(1)).extracting(release -> release.getNumber()).containsExactly(4, 3);
        assertThat(keepingTwo.storage.installed(1)).containsExactly(3, 4);
    }

    // ---------- 插件、搜索、登录 ----------

    @Test
    void pluginSettingsReachTheDeliveredConfiguration() {
        createSite();

        gateway.pluginService.put(gateway.admin, PluginLocation.site(1), "rate-limiting",
                override(Map.of("second", 50)));

        assertThat(gateway.pluginsOf(1).rateLimit().getSecond()).isEqualTo(50);
        assertThat(gateway.pluginService.effective(gateway.admin, 1, 1).getPlugins())
                .filteredOn(plugin -> plugin.getName().equals("rate-limiting")).singleElement()
                .satisfies(plugin -> assertThat(plugin.isEnabled()).isTrue());
        assertThat(gateway.audit.last()).isEqualTo("插件 rate-limiting:站点 1设置为覆盖");
        assertThat(gateway.proxy.checked()).isEmpty();
        gateway.pluginService.preview(gateway.admin, PluginLocation.site(1), "rate-limiting", Commands.disabled());
        assertThat(gateway.proxy.checked()).as("预览只检查,不下发").hasSize(1);
    }

    @Test
    void searchesSitesUpstreamsAndUsers() {
        createSite();
        gateway.createUser("webmaster");

        SearchResult found = gateway.searchService.search(gateway.admin, "WEB", 10);

        assertThat(found.getUpstreams().getItems()).singleElement()
                .satisfies(upstream -> assertThat(upstream.getName()).isEqualTo("web"));
        assertThat(found.getUsers().getItems()).singleElement()
                .satisfies(user -> assertThat(user.getName()).isEqualTo("webmaster"));
        assertThat(gateway.searchService.search(gateway.admin, "a.example", 10).getSites().getItems()).singleElement()
                .satisfies(hit -> assertThat(hit.getMatchedDomain()).isEqualTo(DOMAIN));
    }

    @Test
    void authenticatesWithBuiltInAndUserKeys() {
        CurrentUser alice = gateway.createUser("alice");
        CreatedApiKey key = gateway.apiKeyService.create(gateway.admin, alice.getUserId(), "k", null);

        assertThat(gateway.authenticationService.authenticate(GatewayFixture.ADMIN_KEY)).get()
                .satisfies(caller -> assertThat(caller.isAdmin()).isTrue());
        assertThat(gateway.authenticationService.authenticate(key.getKey())).get()
                .satisfies(caller -> assertThat(caller.getName()).isEqualTo("alice"));
        assertThat(gateway.database.apiKeys.get(key.getId()).lastUsedAt).isNotNull();

        gateway.userService.update(alice.getUserId(), UserRole.USER, false);
        assertThat(gateway.authenticationService.authenticate(key.getKey())).as("停用后密钥失效").isEmpty();
        assertThat(gateway.authenticationService.authenticate("gwk_unknown")).isEmpty();
    }

    // ---------- 设置和启动 ----------

    @Test
    void restartKeepsDataAndAppliesNewSettings() {
        createSite();

        GatewayFixture restarted = gateway.restart(
                settings -> settings.adminDomain("admin.example.com", "203.0.113.0/24").maxDomains(1));

        assertThat(restarted.database).isSameAs(gateway.database);
        assertThat(restarted.proxy).isSameAs(gateway.proxy);
        assertThat(restarted.siteService.get(1).getDomains()).containsExactly(DOMAIN);
        assertThat(restarted.adminHost.getAllow()).containsExactly("203.0.113.0/24");
        assertRejected(() -> restarted.siteHostService.add(1, List.of("b.example.com")), Type.INVALID,
                ErrorCode.DOMAIN_LIMIT_EXCEEDED);
        assertRejected(() -> restarted.createSite("admin.example.com", "/", "web"), Type.CONFLICT,
                ErrorCode.DOMAIN_CONFLICT);
        assertThat(restarted.restart().adminHost.getName()).as("没有修改的设置保持不变").isPresent();
    }

    @Test
    void startRunsTheStartupMethods() throws IOException {
        gateway.createSite(site("www.example.com", staticFiles("/")).build());
        gateway.releaseService.publish(1, upload("v1"));
        gateway.storage.point(1, null);
        GatewayFixture withAdminDomain = gateway.restart(settings -> settings.adminDomain("admin.example.com")).start();
        withAdminDomain.certificateIssuer.runOnce();
        assertThat(gateway.storage.active(1)).as("按数据恢复对外生效的版本").isEqualTo(1);
        assertThat(gateway.database.certificates.rows()).extracting(certificate -> certificate.domain)
                .containsExactly("www.example.com", "admin.example.com");

        withAdminDomain.restart(settings -> settings.adminDomain(null)).start();
        assertThat(gateway.database.certificates.rows()).extracting(certificate -> certificate.domain)
                .as("取消管理域名后删除它的证书").containsExactly("www.example.com");

        GatewayFixture occupied = gateway.restart(settings -> settings.adminDomain("www.example.com"));
        assertThatThrownBy(occupied::start).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("测试站点").hasMessageContaining("www.example.com");
    }

    // ---------- 并发 ----------

    @Test
    void concurrentChangesRunOneAtATime() throws Exception {
        gateway.createUpstream("web", "web:80");
        List<Callable<String>> tasks = IntStream.range(0, 8).<Callable<String>>mapToObj(i -> () -> {
            try {
                gateway.createSite("race.example.com", "/", "web");
                return "created";
            } catch (DomainException e) {
                return e.getCode().name();
            }
        }).toList();

        try (var pool = Executors.newFixedThreadPool(8)) {
            assertThat(pool.invokeAll(tasks).stream().map(Future::resultNow).sorted())
                    .containsExactly("DOMAIN_CONFLICT", "DOMAIN_CONFLICT", "DOMAIN_CONFLICT", "DOMAIN_CONFLICT",
                            "DOMAIN_CONFLICT", "DOMAIN_CONFLICT", "DOMAIN_CONFLICT", "created");
        }
        assertThat(gateway.database.sites.size()).isEqualTo(1);
        assertThat(gateway.transaction.begun()).isEqualTo(9);
    }
}
