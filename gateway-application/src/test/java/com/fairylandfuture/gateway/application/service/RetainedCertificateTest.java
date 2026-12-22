package com.fairylandfuture.gateway.application.service;

import com.fairylandfuture.gateway.application.contract.command.SiteCommand;
import com.fairylandfuture.gateway.application.contract.shared.CurrentUser;
import com.fairylandfuture.gateway.application.testkit.FakeProxyServer.Mode;
import com.fairylandfuture.gateway.application.testkit.GatewayFixture;
import com.fairylandfuture.gateway.common.enums.CertificateState;
import com.fairylandfuture.gateway.common.exception.ProxyUnavailableException;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.CertificateStatus;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.IssuedCertificate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static com.fairylandfuture.gateway.application.testkit.Commands.proxy;
import static com.fairylandfuture.gateway.application.testkit.Commands.site;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 修改和删除站点时证书的去留:还绑定着的域名不受影响,移除的域名保留一段时间,同一个所有者重新绑定时直接使用。
 */
class RetainedCertificateTest {

    private static final String A = "a.example.com";
    private static final String B = "b.example.com";
    private static final String C = "c.example.com";

    private final GatewayFixture gateway = new GatewayFixture();

    private static SiteCommand siteOf(String... domains) {
        return site(domains[0], proxy("/", "a")).domains(List.of(domains)).build();
    }

    @BeforeEach
    void createBackend() {
        gateway.createUpstream("a", "a:80");
    }

    private void issue() {
        gateway.certificateIssuer.runOnce();
    }

    private List<String> deliveredCertificates() {
        return gateway.configuration().getCertificates().stream().map(IssuedCertificate::getDomain).toList();
    }

    private int retained() {
        return gateway.database.retainedCertificates.size();
    }

    @Test
    void editingSiteKeepsCertificatesOfRemainingDomains() {
        gateway.createSite(siteOf(B, A));
        issue();
        String chain = gateway.database.certificate(A).chain;

        gateway.siteService.update(gateway.admin, 1, site(A, proxy("/v2/", "a")).domains(List.of(A, C)).build());
        assertThat(deliveredCertificates()).as("移除的域名不再下发证书").containsExactly(A);
        issue();

        assertThat(gateway.authority.issued()).as("只为新增的域名签发").containsExactly(A, B, C);
        assertThat(gateway.database.certificate(A).chain).isEqualTo(chain);
        assertThat(deliveredCertificates()).containsExactly(A, C);
    }

    @Test
    void deletingSiteRemovesCertificates() {
        gateway.createSite(siteOf(A));
        issue();

        gateway.siteService.delete(1);

        assertThat(gateway.database.certificates.size()).isZero();
        assertThat(deliveredCertificates()).isEmpty();
        assertThat(retained()).as("保留一份,误删后重建时使用").isOne();
    }

    @Test
    void reusesCertificateWhenDomainComesBack() {
        gateway.createSite(siteOf(A, B));
        issue();
        Instant renewal = gateway.certificates.findStatus(A).orElseThrow().getNextAttemptAt();

        gateway.siteHostService.remove(1, A);
        assertThat(deliveredCertificates()).containsExactly(B);
        gateway.siteHostService.add(1, List.of(A));

        assertThat(deliveredCertificates()).as("重新绑定后立即使用").containsExactly(A, B);
        assertThat(retained()).isZero();
        issue();
        assertThat(gateway.authority.issued()).hasSize(2);
        assertThat(gateway.certificates.findStatuses(1)).extracting(CertificateStatus::getState)
                .containsOnly(CertificateState.ACTIVE);
        assertThat(gateway.certificates.findStatus(A).orElseThrow().getNextAttemptAt()).isEqualTo(renewal);

        // 修改站点、新建站点和删除站点也一样
        gateway.siteService.update(gateway.admin, 1, siteOf(B));
        gateway.createSite(siteOf(A));
        assertThat(deliveredCertificates()).as("移到新建的站点").containsExactly(A, B);
        gateway.siteService.delete(2);
        assertThat(deliveredCertificates()).containsExactly(B);
        gateway.siteService.update(gateway.admin, 1, siteOf(B, A));
        assertThat(deliveredCertificates()).containsExactly(A, B);
        issue();
        assertThat(gateway.authority.issued()).hasSize(2);
    }

    @Test
    void doesNotReuseCertificateOfAnotherUser() {
        CurrentUser bob = gateway.createUser("bob");
        gateway.createSite(siteOf(A));
        issue();
        gateway.siteService.delete(1);

        gateway.siteService.create(bob, siteOf(A));
        assertThat(deliveredCertificates()).as("上一个所有者的私钥不能交给别人").isEmpty();
        issue();
        assertThat(gateway.authority.issued()).hasSize(2);

        gateway.siteService.delete(2);
        assertThat(retained()).as("两个所有者各有一张").isEqualTo(2);
        gateway.userService.delete(bob.getUserId());
        assertThat(gateway.database.retainedCertificates.rows()).as("删除用户时一起删除").singleElement()
                .satisfies(kept -> assertThat(kept.ownerId).isEqualTo(1));
    }

    @Test
    void retainedCertificatesExpire() {
        gateway.createSite(siteOf(A));
        issue();
        gateway.siteService.delete(1);
        try (SiteServiceLogs logs = SiteServiceLogs.capture()) {
            gateway.certificateService.purgeRetained();
            assertThat(retained()).as("还在保留时间内").isOne();
            assertThat(logs.messages()).as("没有清理时不写日志").isEmpty();
        }

        gateway.database.retainedCertificates.rows()
                .forEach(row -> row.removedAt = Instant.now().minus(Duration.ofHours(169)));
        gateway.createSite(siteOf(A));
        assertThat(deliveredCertificates()).as("超过 7 天,不再使用").isEmpty();
        try (SiteServiceLogs logs = SiteServiceLogs.capture()) {
            gateway.certificateService.purgeRetained();
            assertThat(logs.messages()).containsExactly("已清理 1 张移除域名后保留的证书");
        }
        assertThat(retained()).isZero();
    }

    @Test
    void retentionFollowsTheSetting() {
        gateway.createSite(siteOf(A, B));
        issue();
        gateway.siteHostService.remove(1, A);
        gateway.database.retainedCertificates.rows()
                .forEach(row -> row.removedAt = Instant.now().minus(Duration.ofHours(2)));

        GatewayFixture shorter = gateway.restart(settings -> settings.retainRemoved(Duration.ofHours(1)));
        shorter.siteHostService.add(1, List.of(A));

        assertThat(deliveredCertificates()).containsExactly(B);
        shorter.certificateService.purgeRetained();
        assertThat(retained()).isZero();
    }

    /**
     * 移除没有生效时,证书也要留在原处。
     */
    @Test
    void failedRemovalLeavesTheCertificateInPlace() {
        gateway.createSite(siteOf(A, B));
        issue();
        gateway.proxy.mode = Mode.UNAVAILABLE;

        assertThatThrownBy(() -> gateway.siteHostService.remove(1, A)).isInstanceOf(ProxyUnavailableException.class);
        assertThatThrownBy(() -> gateway.siteService.delete(1)).isInstanceOf(ProxyUnavailableException.class);

        assertThat(retained()).isZero();
        assertThat(gateway.certificates.findAll()).extracting(IssuedCertificate::getDomain).containsExactly(A, B);
    }
}
