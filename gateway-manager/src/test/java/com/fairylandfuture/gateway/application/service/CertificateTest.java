package com.fairylandfuture.gateway.application.service;

import com.fairylandfuture.gateway.FakeKong.Mode;
import com.fairylandfuture.gateway.IntegrationTest;
import com.fairylandfuture.gateway.common.enums.CertificateState;
import com.fairylandfuture.gateway.common.support.Pem;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.CertificateStatus;
import com.fairylandfuture.gateway.domain.repository.CertificateRepository;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.support.TransactionTemplate;
import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class CertificateTest extends IntegrationTest {

    private static final String DOMAIN = "a.example.com";

    @Autowired
    CertificateIssuer worker;
    @Autowired
    CertificateRepository certificates;
    @Autowired
    CertificateServiceApplication service;
    @Autowired
    TransactionTemplate transaction;

    private static Instant in(Duration duration) {
        return Instant.now().plus(duration);
    }

    private static List<Map<String, Object>> kongCertificates() {
        Map<String, List<Map<String, Object>>> config = new Yaml().load(kong.config);
        return config.get("certificates");
    }

    /**
     * 证书链里第一张证书中间的一行,每张证书都不一样。
     */
    private static String lineOf(String chain) {
        List<String> lines = chain.lines().takeWhile(line -> !line.startsWith("-----END")).toList();
        return lines.get(lines.size() / 2);
    }

    private static void assertKeyMatches(X509Certificate certificate, String pem) throws Exception {
        String body = pem.replaceAll("-----[A-Z ]+-----|\\s", "");
        PrivateKey key = KeyFactory.getInstance("EC")
                .generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(body)));
        Signature signature = Signature.getInstance("SHA256withECDSA");
        signature.initSign(key);
        signature.update((byte) 1);
        byte[] signed = signature.sign();
        signature.initVerify(certificate.getPublicKey());
        signature.update((byte) 1);
        assertThat(signature.verify(signed)).isTrue();
    }

    @BeforeEach
    void upstream() {
        createUpstream("a", "a:80");
    }

    @Test
    void issuesCertificateAndForcesHttps() throws Exception {
        createSite(DOMAIN, "/", "a");
        assertThat(list()).hasStatusOk().bodyText().contains("\"state\":\"PENDING\"");
        assertThat(kong.config).contains("acme-challenge").doesNotContain("certificates:", "308");

        worker.runOnce();

        assertThat(list()).bodyText().contains("\"state\":\"ACTIVE\"", "\"lastError\":null");
        assertThat(kong.config).contains("https_redirect_status_code: 308");
        Map<String, Object> entry = kongCertificates().getFirst();
        assertThat(entry.get("snis")).isEqualTo(List.of(Map.of("name", DOMAIN)));
        X509Certificate leaf = Pem.parseCertificate((String) entry.get("cert"));
        assertThat(leaf.getSubjectX500Principal().getName()).isEqualTo("CN=" + DOMAIN);
        assertThat((String) entry.get("cert")).as("包含中间证书").containsPattern("(?s)(BEGIN CERTIFICATE.*){2}");
        assertKeyMatches(leaf, (String) entry.get("key"));
        assertThat(count("acme_challenges")).isZero();
    }

    @Test
    void storesPrivateKeysEncrypted() {
        createSite(DOMAIN, "/", "a");
        worker.runOnce();
        for (String table : List.of("certificates", "acme_accounts")) {
            byte[] stored = jdbc.sql("select private_key from " + table).query(byte[].class).single();
            assertThat(new String(stored, StandardCharsets.ISO_8859_1)).doesNotContain("PRIVATE KEY");
        }
    }

    @Test
    void oneFailingDomainDoesNotAffectOthers() {
        acme.unreachable.add("bad.example.com");
        createSite("bad.example.com\",\"" + DOMAIN, "/", "a");

        worker.runOnce();

        assertThat(certificates.findStatuses(1)).satisfiesExactly(
                bad -> {
                    assertThat(bad.getState()).isEqualTo(CertificateState.FAILED);
                    assertThat(bad.getLastError()).contains("Connection refused");
                    assertThat(bad.getNextAttemptAt()).isCloseTo(in(Duration.ofMinutes(15)), within(1, ChronoUnit.MINUTES));
                },
                good -> assertThat(good.getState()).isEqualTo(CertificateState.ACTIVE));
        // 没有证书的域名继续允许 HTTP
        assertThat(kong.config).containsOnlyOnce("https_redirect_status_code: 308");
        assertThat(count("acme_challenges")).isZero();
    }

    @Test
    void waitsLongerAfterEachFailureAndCanBeRetriedManually() {
        acme.unreachable.add(DOMAIN);
        createSite(DOMAIN, "/", "a");
        worker.runOnce();
        worker.runOnce(); // 还没到重试时间
        assertThat(certificates.countFailures(DOMAIN)).isEqualTo(1);
        assertThat(retry()).hasStatus(409);

        makeDue();
        worker.runOnce();
        assertThat(status().getNextAttemptAt()).isCloseTo(in(Duration.ofHours(1)), within(1, ChronoUnit.MINUTES));

        acme.unreachable.clear();
        jdbc.sql("update certificates set last_attempt_at = now() - interval '16 minutes'").update();
        assertThat(retry()).hasStatusOk();
        worker.runOnce();
        assertThat(status().getState()).isEqualTo(CertificateState.ACTIVE);
        assertThat(certificates.countFailures(DOMAIN)).isZero();
    }

    @Test
    void renewsWhenDue() {
        createSite(DOMAIN, "/", "a");
        worker.runOnce();
        String first = kongCertificates().getFirst().get("cert").toString();
        assertThat(status().getNextAttemptAt()).isBetween(acme.renewalStart, acme.renewalEnd);
        worker.runOnce();
        assertThat(acme.issued).as("没到时间不续期").isEqualTo(1);

        makeDue();
        worker.runOnce();

        assertThat(acme.issued).isEqualTo(2);
        assertThat(acme.replaces).hasSize(1);
        assertThat(kongCertificates()).hasSize(1).first()
                .satisfies(entry -> assertThat(entry.get("cert")).isNotEqualTo(first));
        assertThat(unconfirmed()).as("Kong 已经接受,不再保留旧证书").isZero();
    }

    @Test
    void renewsAsPlainOrderWhenReplacesIsRejected() {
        createSite(DOMAIN, "/", "a");
        worker.runOnce();
        acme.rejectReplaces = true;
        makeDue();
        worker.runOnce();
        assertThat(acme.issued).isEqualTo(2);
    }

    @Test
    void keepsOldCertificateWhenRenewalFails() {
        createSite(DOMAIN, "/", "a");
        worker.runOnce();
        String before = kong.config;
        acme.unreachable.add(DOMAIN);
        makeDue();

        worker.runOnce();

        assertThat(kong.config).isEqualTo(before);
        assertThat(status().getState()).isEqualTo(CertificateState.ACTIVE);
        assertThat(status().getLastError()).contains("Connection refused");
    }

    @Test
    void renewsEarlyWhenCertificateAuthorityAsks() {
        createSite(DOMAIN, "/", "a");
        worker.runOnce();
        acme.renewalStart = Instant.now().minus(Duration.ofHours(2));
        acme.renewalEnd = Instant.now().minus(Duration.ofHours(1));
        worker.runOnce();
        assertThat(acme.issued).as("12 小时内不重复查询").isEqualTo(1);

        jdbc.sql("update certificates set renewal_checked_at = now() - interval '13 hours'").update();
        worker.runOnce();
        worker.runOnce();
        assertThat(acme.issued).as("新证书不会马上又续期").isEqualTo(2);
    }

    @Test
    void reissuesAfterSwitchingCertificateAuthority() {
        createSite(DOMAIN, "/", "a");
        worker.runOnce();
        switchCertificateAuthority();
        worker.runOnce();
        assertThat(acme.issued).isEqualTo(2);
        assertThat(acme.replaces).as("旧证书不属于当前机构").isEmpty();
    }

    /**
     * 申请前已经推迟了下次时间,更换证书机构后也要遵守:申请途中重启,不能马上再申请。
     */
    @Test
    void restartDuringReissueAfterSwitchingCertificateAuthorityWaits() {
        createSite(DOMAIN, "/", "a");
        worker.runOnce();
        switchCertificateAuthority();
        assertThat(certificates.markAttempt(DOMAIN, in(Duration.ofMinutes(15)))).isTrue(); // 开始申请后重启

        worker.runOnce();
        assertThat(acme.issued).as("15 分钟内不再申请").isEqualTo(1);

        passMinutes(16);
        worker.runOnce();
        assertThat(acme.issued).isEqualTo(2);
        assertThat(status().getState()).isEqualTo(CertificateState.ACTIVE);
    }

    @Test
    void registersAgainWhenAccountWasDeleted() {
        createSite(DOMAIN, "/", "a");
        worker.runOnce();
        acme.forgetAccounts();
        makeDue();
        worker.runOnce();
        assertThat(acme.issued).isEqualTo(2);
        assertThat(count("acme_accounts")).isEqualTo(1);
    }

    @Test
    void respectsRetryAfterWhenRateLimited() {
        acme.rateLimited = true;
        createSite(DOMAIN, "/", "a");
        worker.runOnce();
        assertThat(status().getLastError()).contains("too many certificates");
        assertThat(status().getNextAttemptAt()).isCloseTo(in(Duration.ofDays(2)), within(1, ChronoUnit.MINUTES));
    }

    /**
     * 大量域名一起签发时会多次遇到频率限制,不能因此越等越久。
     */
    @Test
    void repeatedRateLimitsDoNotIncreaseTheDelay() {
        acme.rateLimited = true;
        acme.retryAfter = Duration.ofMinutes(1);
        createSite(DOMAIN, "/", "a");
        for (int i = 0; i < 4; i++) {
            makeDue();
            worker.runOnce();
            assertThat(status().getNextAttemptAt()).isCloseTo(in(Duration.ofMinutes(15)), within(1, ChronoUnit.MINUTES));
        }
    }

    /**
     * 签好的证书不能因为 Kong 故障丢失:每次重试都重新签发,会消耗证书机构对同一域名的签发额度。
     */
    @Test
    void keepsCertificateWhileKongIsDownAndAppliesItLater() throws IOException {
        createSite(DOMAIN, "/", "a");
        String before = kong.config;
        kong.mode = Mode.ERROR;
        for (int i = 0; i < 3; i++) {
            worker.runOnce();
            makeFailedDue();
        }

        assertThat(acme.issued).as("Kong 故障期间只签发一次").isEqualTo(1);
        assertThat(status().getState()).isEqualTo(CertificateState.ACTIVE);
        assertThat(status().getLastError()).as("Kong 没有响应不算签发失败").isNull();
        assertThat(kong.config).isEqualTo(before);

        kong.mode = Mode.ACCEPT;
        reconcile();

        assertThat(kongCertificates()).singleElement()
                .satisfies(entry -> assertThat(entry.get("snis")).isEqualTo(List.of(Map.of("name", DOMAIN))));
        assertThat(Files.readString(kongYml())).isEqualTo(kong.config);
        assertThat(acme.issued).isEqualTo(1);
        assertThat(unconfirmed()).isZero();
    }

    /**
     * 目录没有权限、磁盘满等原因写不了 kong.yml 时,签好的证书同样不能丢失。
     */
    @Test
    void keepsCertificateWhenKongYmlCannotBeWrittenAndWritesItLater() throws IOException {
        createSite(DOMAIN, "/", "a");
        Files.delete(kongYml());
        Path blocker = Files.createDirectories(kongYml().resolve("blocker")); // 不为空的目录不能被文件替换
        try {
            for (int i = 0; i < 3; i++) {
                worker.runOnce();
                makeFailedDue();
            }

            assertThat(acme.issued).as("kong.yml 写不进去期间只签发一次").isEqualTo(1);
            assertThat(status().getState()).isEqualTo(CertificateState.ACTIVE);
            assertThat(status().getLastError()).as("写不了 kong.yml 不算签发失败").isNull();
            assertThat(kongCertificates()).as("Kong 已经加载").hasSize(1);
        } finally {
            Files.deleteIfExists(blocker);
            Files.deleteIfExists(kongYml());
        }

        reconcile();

        assertThat(kongCertificates()).hasSize(1);
        assertThat(Files.readString(kongYml())).isEqualTo(kong.config);
        assertThat(acme.issued).isEqualTo(1);
        assertThat(unconfirmed()).isZero();
    }

    /**
     * Kong 明确拒绝的证书不能留在配置里,否则之后的所有修改都会被拒绝。
     */
    @Test
    void discardsCertificateRejectedByKong() {
        createSite(DOMAIN, "/", "a");
        String before = kong.config;
        kong.mode = Mode.REJECT;
        worker.runOnce();

        assertThat(status().getState()).isEqualTo(CertificateState.FAILED);
        assertThat(status().getLastError()).contains("Kong 拒绝");
        assertThat(kong.config).isEqualTo(before);

        kong.mode = Mode.ACCEPT;
        assertThat(createSite("b.example.com", "/", "a")).hasStatus(201);
        assertThat(kong.config).doesNotContain("certificates:");
    }

    /**
     * Kong 没有响应时保存的证书还没有经过 Kong 的检查。Kong 恢复后拒绝它时只去掉这张证书,
     * 否则它一直留在配置里,之后的所有修改都会被拒绝。
     */
    @Test
    void changesStillWorkWhenKongLaterRejectsCertificateSavedWhileItWasDown() throws IOException {
        createSite(DOMAIN, "/", "a");
        kong.mode = Mode.ERROR;
        worker.runOnce();
        kong.rejectIfContains = lineOf(chainOf(DOMAIN));
        kong.mode = Mode.ACCEPT;

        assertThat(createSite("b.example.com", "/", "a")).hasStatus(201);

        assertThat(kong.config).contains("b.example.com").doesNotContain("certificates:");
        assertThat(Files.readString(kongYml())).isEqualTo(kong.config);
        assertThat(statusOf(DOMAIN).getState()).isEqualTo(CertificateState.FAILED);
        assertThat(statusOf(DOMAIN).getLastError()).contains("Kong 拒绝", "declarative config is invalid");
        assertThat(unconfirmed()).isZero();
        int loads = kong.loads;
        reconcile();
        assertThat(kong.loads).as("数据库与 Kong 一致,不用再下发").isEqualTo(loads);

        kong.rejectIfContains = null;
        makeFailedDue();
        worker.runOnce();
        assertThat(acme.issued).as("重新申请被拒绝的证书,并申请 b.example.com 的证书").isEqualTo(3);
        assertThat(kongCertificates()).hasSize(2);
    }

    @Test
    void restoresPreviousCertificateWhenKongRejectsRenewalSavedWhileItWasDown() throws IOException {
        createSite(DOMAIN, "/", "a");
        worker.runOnce();
        Map<String, Object> first = kongCertificates().getFirst();
        Instant expiresAt = status().getExpiresAt();
        kong.mode = Mode.ERROR;
        makeDue();
        worker.runOnce();
        assertThat(acme.issued).isEqualTo(2);
        kong.rejectIfContains = lineOf(chainOf(DOMAIN));
        kong.mode = Mode.ACCEPT;

        reconcile();

        assertThat(kongCertificates()).containsExactly(first);
        assertThat(Files.readString(kongYml())).isEqualTo(kong.config);
        assertThat(status().getState()).isEqualTo(CertificateState.ACTIVE);
        assertThat(status().getLastError()).contains("Kong 拒绝", "原来的证书");
        assertThat(status().getExpiresAt()).isEqualTo(expiresAt);
        assertThat(unconfirmed()).isZero();
        int loads = kong.loads;
        reconcile();
        assertThat(kong.loads).as("数据库里恢复的就是原来的证书和私钥").isEqualTo(loads);
    }

    @Test
    void onlyTheRejectedCertificateIsRemoved() {
        createSite(DOMAIN, "/", "a");
        createSite("b.example.com", "/", "a");
        kong.mode = Mode.ERROR;
        worker.runOnce();
        assertThat(acme.issued).isEqualTo(2);
        kong.rejectIfContains = lineOf(chainOf(DOMAIN));
        kong.mode = Mode.ACCEPT;

        reconcile();

        assertThat(kongCertificates()).singleElement().satisfies(entry ->
                assertThat(entry.get("snis")).isEqualTo(List.of(Map.of("name", "b.example.com"))));
        assertThat(statusOf(DOMAIN).getState()).isEqualTo(CertificateState.FAILED);
        assertThat(statusOf("b.example.com").getState()).isEqualTo(CertificateState.ACTIVE);
        assertThat(statusOf("b.example.com").getLastError()).isNull();
        assertThat(unconfirmed()).isZero();
        int loads = kong.loads;
        reconcile();
        assertThat(kong.loads).isEqualTo(loads);
    }

    /**
     * 去掉没有确认的证书后 Kong 仍然拒绝,说明问题不在这些证书,不能丢掉它们。
     */
    @Test
    void keepsCertificateSavedWhileKongWasDownWhenKongRejectsForAnotherReason() {
        createSite(DOMAIN, "/", "a");
        kong.mode = Mode.ERROR;
        worker.runOnce();
        kong.mode = Mode.ACCEPT;
        kong.rejectIfContains = "b.example.com";

        assertThat(createSite("b.example.com", "/", "a")).hasStatus(422).bodyText().contains("KONG_REJECTED");

        assertThat(status().getLastError()).isNull();
        assertThat(unconfirmed()).isOne();
        kong.rejectIfContains = null;
        reconcile();
        assertThat(kongCertificates()).hasSize(1);
        assertThat(unconfirmed()).isZero();
        assertThat(acme.issued).isEqualTo(1);
    }

    /**
     * 移除域名时保留的证书可能还没有经过 Kong 的检查,重新绑定后同样要等 Kong 接受。
     */
    @Test
    void reusedCertificateIsDroppedWhenKongRejectsIt() {
        createSite(DOMAIN + "\",\"b.example.com", "/", "a");
        kong.mode = Mode.ERROR;
        worker.runOnce();
        kong.rejectIfContains = lineOf(chainOf(DOMAIN));
        kong.mode = Mode.ACCEPT;
        assertThat(call(HttpMethod.DELETE, "/api/v1/sites/1/domains/" + DOMAIN, null)).hasStatus(204);
        assertThat(count("retained_certificates")).isOne();

        assertThat(call(HttpMethod.POST, "/api/v1/sites/1/domains", "{\"domains\":[\"" + DOMAIN + "\"]}"))
                .hasStatusOk();

        assertThat(kongCertificates()).singleElement().satisfies(entry ->
                assertThat(entry.get("snis")).isEqualTo(List.of(Map.of("name", "b.example.com"))));
        assertThat(statusOf(DOMAIN).getState()).isEqualTo(CertificateState.FAILED);
        assertThat(statusOf(DOMAIN).getLastError()).contains("Kong 拒绝");
        kong.rejectIfContains = null;
        makeFailedDue();
        worker.runOnce();
        assertThat(acme.issued).isEqualTo(3);
        assertThat(kongCertificates()).hasSize(2);
    }

    @Test
    void editingSiteKeepsCertificatesOfRemainingDomains() {
        createSite("b.example.com\",\"" + DOMAIN, "/", "a");
        worker.runOnce();
        assertThat(acme.issued).isEqualTo(2);

        assertThat(call(HttpMethod.PUT, "/api/v1/sites/1", site(DOMAIN + "\",\"c.example.com", "/v2/", "a")))
                .hasStatusOk().bodyText().contains("[\"a.example.com\",\"c.example.com\"]");
        worker.runOnce();

        assertThat(acme.issued).as("只为新增的域名签发").isEqualTo(3);
        assertThat(kongCertificates()).extracting(entry -> entry.get("snis").toString())
                .containsExactly("[{name=a.example.com}]", "[{name=c.example.com}]");
    }

    @Test
    void deletingSiteRemovesCertificates() {
        createSite(DOMAIN, "/", "a");
        worker.runOnce();
        call(HttpMethod.DELETE, "/api/v1/sites/1", null);
        assertThat(count("certificates")).isZero();
        assertThat(kong.config).doesNotContain("certificates:", "PRIVATE KEY");
        assertThat(list()).hasStatus(404);
    }

    // ---------- 单个域名重试 ----------

    @Test
    void retriesOneDomainWithItsOwnCooldown() {
        acme.unreachable.addAll(List.of("b.example.com", "c.example.com"));
        createSite(DOMAIN + "\",\"b.example.com\",\"c.example.com", "/", "a");
        worker.runOnce();
        jdbc.sql("update certificates set last_attempt_at = now() - interval '16 minutes' where domain = 'b.example.com'")
                .update();

        MvcTestResult cooling = retry("c.example.com");
        assertThat(cooling).hasStatus(409).bodyJson().isLenientlyEqualTo("{\"errorCode\":\"RETRY_COOLDOWN\"}");
        String retryAt = JsonPath.read(text(cooling), "$.details.retryAt");
        assertThat(Instant.parse(retryAt)).isCloseTo(in(Duration.ofMinutes(15)), within(1, ChronoUnit.MINUTES));

        acme.unreachable.clear();
        assertThat(retry("B.example.com")).hasStatusOk().bodyText().contains("\"domain\":\"b.example.com\"");
        worker.runOnce();
        assertThat(certificates.findStatuses(1)).extracting(CertificateStatus::getState).containsExactly(
                CertificateState.ACTIVE, CertificateState.ACTIVE, CertificateState.FAILED);
    }

    @Test
    void explainsWhyADomainCannotBeRetried() {
        createSite(DOMAIN, "/", "a");
        createSite("b.example.com", "/", "a");
        assertThat(retry(DOMAIN)).hasStatus(409).bodyText().contains("NO_FAILED_CERTIFICATE");
        worker.runOnce();
        assertThat(retry(DOMAIN)).hasStatus(409).bodyText().contains("NO_FAILED_CERTIFICATE");
        assertThat(retry("b.example.com")).as("属于其他站点").hasStatus(404).bodyText().contains("DOMAIN_NOT_FOUND");
    }

    /**
     * 后台任务运行时,另一个请求正在移除域名,还没有提交。
     */
    @Test
    void removingDomainDoesNotInterruptOthers() throws Exception {
        createSite(DOMAIN + "\",\"b.example.com", "/", "a");
        try (var pool = Executors.newSingleThreadExecutor()) {
            transaction.executeWithoutResult(status -> {
                jdbc.sql("delete from site_domains where domain = ?").param(DOMAIN).update();
                assertThat(pool.submit(() -> certificates.createMissing(null))).succeedsWithin(Duration.ofSeconds(5));
            });
        }
        assertThat(jdbc.sql("select domain from certificates").query(String.class).list()).containsExactly("b.example.com");
    }

    @Test
    void failedRenewalDoesNotAffectOtherDomains() {
        createSite("bad.example.com\",\"" + DOMAIN, "/", "a");
        worker.runOnce();
        acme.unreachable.add("bad.example.com");
        makeDue();
        worker.runOnce();
        assertThat(certificates.findStatuses(1)).extracting(CertificateStatus::getLastError)
                .satisfiesExactly(bad -> assertThat(bad).contains("Connection refused"), good -> assertThat(good).isNull());
        assertThat(acme.issued).isEqualTo(3);
        assertThat(kongCertificates()).hasSize(2);
    }

    // ---------- 移除域名后保留证书 ----------

    @Test
    void reusesCertificateWhenDomainComesBack() {
        createSite(DOMAIN + "\",\"b.example.com", "/", "a");
        worker.runOnce();
        Instant renewal = status().getNextAttemptAt();

        assertThat(call(HttpMethod.DELETE, "/api/v1/sites/1/domains/" + DOMAIN, null)).hasStatus(204);
        assertThat(kongCertificates()).hasSize(1);
        assertThat(call(HttpMethod.POST, "/api/v1/sites/1/domains", "{\"domains\":[\"" + DOMAIN + "\"]}")).hasStatusOk();
        assertThat(kongCertificates()).as("重新绑定后立即使用").hasSize(2);
        assertThat(count("retained_certificates")).isZero();
        worker.runOnce();
        assertThat(acme.issued).isEqualTo(2);
        assertThat(certificates.findStatuses(1)).allSatisfy(status ->
                assertThat(status.getState()).isEqualTo(CertificateState.ACTIVE));
        assertThat(certificates.findStatuses(1).getLast().getNextAttemptAt()).isEqualTo(renewal);

        // 修改站点和删除站点也一样
        call(HttpMethod.PUT, "/api/v1/sites/1", site("b.example.com", "/", "a"));
        createSite(DOMAIN, "/", "a");
        call(HttpMethod.DELETE, "/api/v1/sites/2", null);
        call(HttpMethod.PUT, "/api/v1/sites/1", site("b.example.com\",\"" + DOMAIN, "/", "a"));
        worker.runOnce();
        assertThat(acme.issued).isEqualTo(2);
        assertThat(kongCertificates()).hasSize(2);
    }

    @Test
    void doesNotReuseCertificateOfAnotherUser() {
        long bob = createUser("bob");
        createSite(DOMAIN, "/", "a");
        worker.runOnce();
        call(HttpMethod.DELETE, "/api/v1/sites/1", null);

        call(HttpMethod.POST, "/api/v1/sites", site(DOMAIN, "/", "a").replaceFirst("\\{", "{\"owner\":\"bob\","));
        assertThat(kong.config).doesNotContain("certificates:");
        worker.runOnce();
        assertThat(acme.issued).isEqualTo(2);

        call(HttpMethod.DELETE, "/api/v1/sites/2", null);
        assertThat(count("retained_certificates")).isEqualTo(2);
        assertThat(call(HttpMethod.DELETE, "/api/v1/users/" + bob, null)).hasStatus(204);
        assertThat(count("retained_certificates")).as("删除用户时一起删除").isEqualTo(1);
    }

    @Test
    void retainedCertificatesExpire() {
        createSite(DOMAIN, "/", "a");
        worker.runOnce();
        call(HttpMethod.DELETE, "/api/v1/sites/1", null);
        service.purgeRetained();
        assertThat(count("retained_certificates")).isEqualTo(1);

        jdbc.sql("update retained_certificates set removed_at = now() - interval '169 hours'").update();
        createSite(DOMAIN, "/", "a");
        assertThat(kong.config).as("超过 7 天,不再使用").doesNotContain("certificates:");
        service.purgeRetained();
        assertThat(count("retained_certificates")).isZero();
    }

    private long createUser(String name) {
        return ((Number) JsonPath.read(text(call(HttpMethod.POST, "/api/v1/users",
                "{\"name\":\"" + name + "\",\"role\":\"USER\"}")), "$.data.id")).longValue();
    }

    private static String text(MvcTestResult result) {
        return new String(result.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8);
    }

    private MvcTestResult retry(String domain) {
        return call(HttpMethod.POST, "/api/v1/sites/1/certificates/" + domain + "/retry", null);
    }

    private MvcTestResult list() {
        return call(HttpMethod.GET, "/api/v1/sites/1/certificates", null);
    }

    private MvcTestResult retry() {
        return call(HttpMethod.POST, "/api/v1/sites/1/certificates/retry", null);
    }

    private CertificateStatus status() {
        return certificates.findStatuses(1).getFirst();
    }

    private CertificateStatus statusOf(String domain) {
        return certificates.findStatus(domain).orElseThrow();
    }

    private String chainOf(String domain) {
        return jdbc.sql("select chain from certificates where domain = ?").param(domain).query(String.class).single();
    }

    /**
     * 还在等 Kong 确认,或者确认后没有清掉旧证书的记录数。
     */
    private int unconfirmed() {
        return jdbc.sql("select count(*) from certificates where unconfirmed or previous_chain is not null")
                .query(Integer.class).single();
    }

    private void makeDue() {
        jdbc.sql("update certificates set next_attempt_at = now()").update();
    }

    /**
     * 当前的证书改为另一个证书机构签发的,像从测试环境换到正式环境。测试环境的证书是一段时间以前申请的。
     */
    private void switchCertificateAuthority() {
        jdbc.sql("update certificates set directory = 'acme://old', last_attempt_at = now() - interval '1 hour'")
                .update();
    }

    /**
     * 相当于过去了几分钟:上次申请和下次申请的时间都提前。
     */
    private void passMinutes(int minutes) {
        jdbc.sql("""
                update certificates
                set last_attempt_at = last_attempt_at - make_interval(mins => ?),
                    next_attempt_at = next_attempt_at - make_interval(mins => ?)""")
                .param(minutes).param(minutes).update();
    }

    /**
     * 只让失败的证书到重试时间,相当于时间过去了一段,还没到续期的时候。
     */
    private void makeFailedDue() {
        jdbc.sql("update certificates set next_attempt_at = now() where last_error is not null").update();
    }
}
