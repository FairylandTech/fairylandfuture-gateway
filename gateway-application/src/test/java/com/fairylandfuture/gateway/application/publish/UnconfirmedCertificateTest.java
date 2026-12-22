package com.fairylandfuture.gateway.application.publish;

import com.fairylandfuture.gateway.application.publish.ConfigPublisher.DurableChange;
import com.fairylandfuture.gateway.application.testkit.FakeProxyServer;
import com.fairylandfuture.gateway.application.testkit.FakeProxyServer.Mode;
import com.fairylandfuture.gateway.application.testkit.GatewayFixture;
import com.fairylandfuture.gateway.application.testkit.Rows.CertificateRow;
import com.fairylandfuture.gateway.application.testkit.TestCertificates;
import com.fairylandfuture.gateway.common.enums.CertificateState;
import com.fairylandfuture.gateway.common.exception.ProxyRejectedException;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.CertificateStatus;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.IssuedCertificate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

import static com.fairylandfuture.gateway.application.testkit.Commands.proxy;
import static com.fairylandfuture.gateway.application.testkit.Commands.site;
import static com.fairylandfuture.gateway.application.testkit.FakeProxyServer.hasCertificateOf;
import static com.fairylandfuture.gateway.application.testkit.FakeProxyServer.hasChain;
import static com.fairylandfuture.gateway.application.testkit.FakeProxyServer.hasSiteDomain;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

/**
 * 签好的证书怎样交给 Kong。证书丢了只能重新申请,会消耗证书机构对同一域名的签发额度,所以 Kong 没有响应时先保存、等待确认;
 * Kong 明确拒绝的又不能留在配置里,否则之后的所有修改都会被拒绝。
 */
class UnconfirmedCertificateTest {

    private static final String A = "a.example.com";
    private static final String B = "b.example.com";

    private final GatewayFixture gateway = new GatewayFixture();

    @BeforeEach
    void createSite() {
        gateway.createUpstream("a", "a:80");
        gateway.createSite(A, "/", "a");
    }

    private void issue() {
        gateway.certificateIssuer.runOnce();
    }

    /**
     * 签发时 Kong 没有响应,之后恢复。证书已经保存,Kong 还没有检查过。
     */
    private void issueWhileKongIsDown() {
        gateway.proxy.mode = Mode.UNAVAILABLE;
        issue();
        gateway.proxy.mode = Mode.ACCEPT;
    }

    private CertificateRow row(String domain) {
        return gateway.database.certificate(domain);
    }

    private CertificateStatus status(String domain) {
        return gateway.certificates.findStatus(domain).orElseThrow();
    }

    private List<String> deliveredCertificates() {
        return gateway.configuration().getCertificates().stream().map(IssuedCertificate::getDomain).toList();
    }

    /**
     * 还在等 Kong 确认,或者确认后没有清掉旧证书的记录数。
     */
    private long unconfirmed() {
        return gateway.database.certificates.stream().filter(row -> row.unconfirmed || row.previousChain != null).count();
    }

    /**
     * 只让失败的证书到重试时间,相当于时间过去了一段,还没到续期的时候。
     */
    private void makeFailedDue() {
        gateway.database.certificates.where(row -> row.lastError != null)
                .forEach(row -> row.nextAttemptAt = Instant.now());
    }

    private void assertInSync() {
        assertThat(gateway.proxy.fileMatchesLoaded()).isTrue();
        int requests = gateway.proxy.requests.get();
        gateway.reconcile();
        assertThat(gateway.proxy.requests).as("数据与 Kong 一致,不用再下发").hasValue(requests);
    }

    // ---------- 先保存,以后再下发 ----------

    @Test
    void keepsCertificateWhileKongIsDownAndAppliesItLater() {
        String before = gateway.proxy.loadedText();
        gateway.proxy.mode = Mode.UNAVAILABLE;
        for (int i = 0; i < 3; i++) {
            issue();
            makeFailedDue();
        }

        assertThat(gateway.authority.issued()).as("Kong 故障期间只签发一次").containsExactly(A);
        assertThat(status(A).getState()).isEqualTo(CertificateState.ACTIVE);
        assertThat(status(A).getLastError()).as("Kong 没有响应不算签发失败").isNull();
        assertThat(gateway.proxy.loadedText()).isEqualTo(before);
        assertThat(unconfirmed()).isOne();

        gateway.proxy.mode = Mode.ACCEPT;
        gateway.reconcile();

        assertThat(deliveredCertificates()).containsExactly(A);
        assertThat(unconfirmed()).isZero();
        assertInSync();
        assertThat(gateway.authority.issued()).hasSize(1);
    }

    /**
     * 目录没有权限、磁盘满等原因写不了 kong.yml 时,签好的证书同样不能丢失。
     */
    @Test
    void keepsCertificateWhenKongYmlCannotBeWrittenAndWritesItLater() {
        gateway.proxy.mode = Mode.FILE_ERROR;
        for (int i = 0; i < 3; i++) {
            issue();
            makeFailedDue();
        }

        assertThat(gateway.authority.issued()).as("kong.yml 写不进去期间只签发一次").containsExactly(A);
        assertThat(status(A).getState()).isEqualTo(CertificateState.ACTIVE);
        assertThat(status(A).getLastError()).as("写不了 kong.yml 不算签发失败").isNull();
        assertThat(deliveredCertificates()).as("Kong 已经加载").containsExactly(A);
        assertThat(gateway.proxy.fileMatchesLoaded()).isFalse();

        gateway.proxy.mode = Mode.ACCEPT;
        gateway.reconcile();

        assertThat(deliveredCertificates()).containsExactly(A);
        assertThat(unconfirmed()).isZero();
        assertInSync();
        assertThat(gateway.authority.issued()).hasSize(1);
    }

    /**
     * 调用方据此决定记录“已签发”还是“等待自动修复”。
     */
    @Test
    void reportsWhetherTheChangeWasDelivered() {
        gateway.certificates.createMissing(null);

        assertThat(save().isDelivered()).isTrue();
        gateway.proxy.mode = Mode.UNAVAILABLE;
        assertThat(save().isDelivered()).isFalse();
        gateway.proxy.mode = Mode.FILE_ERROR;
        assertThat(save().isDelivered()).isFalse();
        gateway.proxy.mode = Mode.ACCEPT;
        gateway.reconcile();
        gateway.proxy.rejectIf = hasChain(row(A).chain).negate();

        DurableChange rejected = save();

        assertThat(rejected.isDelivered()).as("换回原来的证书后已经下发").isTrue();
        assertThat(rejected.isRejected(A)).isTrue();
        assertThat(rejected.isRejected(B)).isFalse();
    }

    private DurableChange save() {
        IssuedCertificate certificate = TestCertificates.issue(A);
        Instant expiresAt = Instant.now().plus(Duration.ofDays(90));
        return gateway.publisher.changeDurably(() -> gateway.certificates.saveIssued(certificate,
                gateway.authority.directory, expiresAt, expiresAt.minus(Duration.ofDays(30))));
    }

    // ---------- Kong 拒绝 ----------

    /**
     * 去掉这张证书后 Kong 仍然拒绝时,看不出问题在哪里,只能回滚。
     */
    @Test
    void discardsCertificateWhenKongRejectsEverything() {
        String before = gateway.proxy.loadedText();
        gateway.proxy.mode = Mode.REJECT;

        issue();

        assertThat(status(A).getState()).isEqualTo(CertificateState.FAILED);
        assertThat(status(A).getLastError())
                .isEqualTo("证书已签发,但 Kong 拒绝了新的配置,没有保存:" + FakeProxyServer.REJECTION);
        assertThat(gateway.proxy.loadedText()).isEqualTo(before);
        assertThat(unconfirmed()).isZero();

        gateway.proxy.mode = Mode.ACCEPT;
        gateway.createSite(B, "/", "a");
        assertThat(deliveredCertificates()).isEmpty();
    }

    /**
     * 刚签好就被 Kong 拒绝:只记一次失败,过一段时间再申请,配置里没有它。
     */
    @Test
    void certificateRejectedOnDeliveryCountsAsOneFailure() {
        gateway.proxy.rejectIf = hasCertificateOf(A);

        issue();

        assertThat(gateway.certificates.countFailures(A)).isOne();
        assertThat(status(A).getNextAttemptAt())
                .isCloseTo(Instant.now().plus(Duration.ofMinutes(15)), within(1, ChronoUnit.MINUTES));
        assertThat(status(A).getState()).isEqualTo(CertificateState.FAILED);
        assertThat(status(A).getLastError())
                .isEqualTo("Kong 拒绝了这张证书,没有使用:" + FakeProxyServer.REJECTION);
        assertThat(row(A).chain).isNull();
        assertThat(deliveredCertificates()).isEmpty();
        assertInSync();
    }

    /**
     * Kong 一直拒绝时,每次重试都要向证书机构申请一张新证书,所以间隔要逐次变长。
     * 证书签好不算成功,Kong 接受之后失败次数才清零。
     */
    @Test
    void retryIntervalGrowsWhileKongKeepsRejectingTheCertificate() {
        gateway.proxy.rejectIf = hasCertificateOf(A);
        issue();

        for (Duration wait : List.of(Duration.ofHours(1), Duration.ofHours(6), Duration.ofHours(24))) {
            makeFailedDue();
            issue();
            assertThat(status(A).getNextAttemptAt())
                    .isCloseTo(Instant.now().plus(wait), within(1, ChronoUnit.MINUTES));
        }
        assertThat(gateway.certificates.countFailures(A)).isEqualTo(4);

        gateway.proxy.rejectIf = configuration -> false;
        makeFailedDue();
        issue();
        assertThat(status(A).getState()).isEqualTo(CertificateState.ACTIVE);
        assertThat(gateway.certificates.countFailures(A)).as("Kong 接受后重新计数").isZero();
    }

    /**
     * Kong 没有响应时保存的证书,Kong 恢复后拒绝时只去掉这张证书,正在进行的修改照常完成。
     */
    @Test
    void changesStillWorkWhenKongLaterRejectsCertificateSavedWhileItWasDown() {
        issueWhileKongIsDown();
        gateway.proxy.rejectIf = hasChain(row(A).chain);

        gateway.createSite(B, "/", "a");

        assertThat(hasSiteDomain(B).test(gateway.configuration())).isTrue();
        assertThat(deliveredCertificates()).isEmpty();
        assertThat(status(A).getState()).isEqualTo(CertificateState.FAILED);
        assertThat(status(A).getLastError()).contains("Kong 拒绝", FakeProxyServer.REJECTION);
        assertThat(unconfirmed()).isZero();
        assertInSync();

        gateway.proxy.rejectIf = configuration -> false;
        makeFailedDue();
        issue();
        assertThat(gateway.authority.issued()).as("重新申请被拒绝的证书,并申请 b.example.com 的证书").hasSize(3);
        assertThat(deliveredCertificates()).containsExactly(A, B);
    }

    @Test
    void restoresPreviousCertificateWhenKongRejectsRenewalSavedWhileItWasDown() {
        issue();
        IssuedCertificate first = gateway.configuration().getCertificates().getFirst();
        Instant expiresAt = status(A).getExpiresAt();
        gateway.authority.validity = Duration.ofDays(30);
        row(A).nextAttemptAt = Instant.now();
        issueWhileKongIsDown();
        assertThat(gateway.authority.issued()).hasSize(2);
        assertThat(status(A).getExpiresAt()).isNotEqualTo(expiresAt);
        gateway.proxy.rejectIf = hasChain(row(A).chain);

        gateway.reconcile();

        assertThat(gateway.configuration().getCertificates()).singleElement().satisfies(restored -> {
            assertThat(restored.getChain()).isEqualTo(first.getChain());
            assertThat(restored.getPrivateKey()).isEqualTo(first.getPrivateKey());
        });
        assertThat(status(A).getState()).isEqualTo(CertificateState.ACTIVE);
        assertThat(status(A).getLastError())
                .isEqualTo("Kong 拒绝了新的证书,继续使用原来的证书:" + FakeProxyServer.REJECTION);
        assertThat(status(A).getExpiresAt()).isEqualTo(expiresAt);
        assertThat(unconfirmed()).isZero();
        assertInSync();
    }

    /**
     * Kong 只说配置无效,不说是哪张证书,要逐张去试。被拒绝的排在前面还是后面,结果应该一样。
     */
    @ParameterizedTest
    @ValueSource(strings = {A, B})
    void onlyTheRejectedCertificateIsRemoved(String bad) {
        String good = bad.equals(A) ? B : A;
        gateway.createSite(B, "/", "a");
        issueWhileKongIsDown();
        assertThat(gateway.authority.issued()).hasSize(2);
        gateway.proxy.rejectIf = hasChain(row(bad).chain);

        gateway.reconcile();

        assertThat(deliveredCertificates()).containsExactly(good);
        assertThat(status(bad).getState()).isEqualTo(CertificateState.FAILED);
        assertThat(status(good).getState()).isEqualTo(CertificateState.ACTIVE);
        assertThat(status(good).getLastError()).isNull();
        assertThat(gateway.certificates.countFailures(good)).isZero();
        assertThat(unconfirmed()).isZero();
        assertInSync();
    }

    @Test
    void everyRejectedCertificateIsRemoved() {
        gateway.siteHostService.add(1, List.of(B, "c.example.com"));
        issueWhileKongIsDown();
        gateway.proxy.rejectIf = hasChain(row(A).chain).or(hasChain(row("c.example.com").chain));

        gateway.reconcile();

        assertThat(deliveredCertificates()).containsExactly(B);
        assertThat(gateway.certificates.findStatuses(1)).extracting(CertificateStatus::getState)
                .containsExactly(CertificateState.FAILED, CertificateState.ACTIVE, CertificateState.FAILED);
        assertInSync();
    }

    /**
     * 去掉没有确认的证书后 Kong 仍然拒绝,说明问题不在这些证书,不能丢掉它们。
     */
    @Test
    void keepsCertificateSavedWhileKongWasDownWhenKongRejectsForAnotherReason() {
        issueWhileKongIsDown();
        gateway.proxy.rejectIf = hasSiteDomain(B);

        assertThatThrownBy(() -> gateway.createSite(B, "/", "a")).isInstanceOf(ProxyRejectedException.class);

        assertThat(status(A).getLastError()).isNull();
        assertThat(unconfirmed()).isOne();
        gateway.proxy.rejectIf = configuration -> false;
        gateway.reconcile();
        assertThat(deliveredCertificates()).containsExactly(A);
        assertThat(unconfirmed()).isZero();
        assertThat(gateway.authority.issued()).hasSize(1);
    }

    /**
     * 试到一半 Kong 又没有响应:还不知道是哪一张,全部留着,下次再试。
     */
    @ParameterizedTest
    @EnumSource(value = Mode.class, names = {"UNAVAILABLE", "ERROR_AFTER_LOADING"})
    void keepsCertificatesWhenKongGoesDownWhileTheyAreBeingTried(Mode failure) {
        gateway.createSite(B, "/", "a");
        issueWhileKongIsDown();
        String rejected = row(A).chain;
        int start = gateway.proxy.received().size();
        gateway.proxy.rejectIf = configuration -> {
            // 第一次是完整的配置,第二次去掉了全部待确认的证书,第三次开始逐张加回去
            if (gateway.proxy.received().size() == start + 3) {
                gateway.proxy.mode = failure;
                return false;
            }
            return hasChain(rejected).test(configuration);
        };

        // 自动修复读取 Kong 的状态之后才出错,与普通的没有响应一样处理
        gateway.reconcile();

        assertThat(status(A).getLastError()).isNull();
        assertThat(status(B).getLastError()).isNull();
        assertThat(unconfirmed()).isEqualTo(2);

        gateway.proxy.mode = Mode.ACCEPT;
        gateway.proxy.rejectIf = hasChain(rejected);
        gateway.reconcile();
        assertThat(deliveredCertificates()).containsExactly(B);
        assertInSync();
    }

    /**
     * 移除域名时保留的证书可能还没有经过 Kong 的检查,重新绑定后同样要等 Kong 接受。
     */
    @Test
    void reusedCertificateIsDroppedWhenKongRejectsIt() {
        gateway.siteService.update(gateway.admin, 1, site(A, proxy("/", "a")).domains(List.of(A, B)).build());
        issueWhileKongIsDown();
        gateway.proxy.rejectIf = hasChain(row(A).chain);
        gateway.siteHostService.remove(1, A);
        assertThat(gateway.database.retainedCertificates.size()).isOne();

        gateway.siteHostService.add(1, List.of(A));

        assertThat(deliveredCertificates()).containsExactly(B);
        assertThat(status(A).getState()).isEqualTo(CertificateState.FAILED);
        assertThat(status(A).getLastError()).contains("Kong 拒绝");
        gateway.proxy.rejectIf = configuration -> false;
        makeFailedDue();
        issue();
        assertThat(gateway.authority.issued()).hasSize(3);
        assertThat(deliveredCertificates()).containsExactly(A, B);
    }
}
