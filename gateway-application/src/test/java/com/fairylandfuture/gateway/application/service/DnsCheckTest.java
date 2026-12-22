package com.fairylandfuture.gateway.application.service;

import com.fairylandfuture.gateway.application.testkit.GatewayFixture;
import com.fairylandfuture.gateway.common.enums.CertificateState;
import com.fairylandfuture.gateway.common.enums.ErrorCode;
import com.fairylandfuture.gateway.common.exception.DomainException.Type;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.CertificateStatus;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.IssuedCertificate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

import static com.fairylandfuture.gateway.application.testkit.Commands.proxy;
import static com.fairylandfuture.gateway.application.testkit.Commands.site;
import static com.fairylandfuture.gateway.application.testkit.DomainAssertions.assertRejected;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/**
 * 设置了公网 IP 时,域名解析正确后才申请证书。
 */
class DnsCheckTest {

    private static final String READY = "ready.example.com";
    private static final String WRONG = "wrong.example.com";
    private static final String NONE = "none.example.com";

    private final GatewayFixture gateway = new GatewayFixture(settings -> settings.publicIps("203.0.113.5"));
    private final CertificateIssuer issuer = gateway.certificateIssuer;

    @BeforeEach
    void createSites() {
        gateway.createUpstream("a", "a:80");
        gateway.createSite(site(READY, proxy("/", "a")).domains(List.of(READY, WRONG, NONE)).build());
        gateway.resolver.resolvesTo(READY, "203.0.113.5");
        gateway.resolver.resolvesTo(WRONG, "198.51.100.9");
        gateway.resolver.resolvesTo(NONE);
    }

    @Test
    void waitsUntilDomainPointsHere() {
        issuer.runOnce();

        assertThat(gateway.authority.issued()).containsExactly(READY);
        assertThat(statuses()).satisfiesExactly(
                ready -> assertThat(ready.getState()).isEqualTo(CertificateState.ACTIVE),
                wrong -> {
                    assertThat(wrong.getState()).isEqualTo(CertificateState.PENDING);
                    assertThat(wrong.getLastError()).contains("198.51.100.9", "203.0.113.5");
                    assertThat(wrong.getNextAttemptAt())
                            .isCloseTo(Instant.now().plus(Duration.ofMinutes(5)), within(1, ChronoUnit.MINUTES));
                },
                none -> {
                    assertThat(none.getState()).isEqualTo(CertificateState.PENDING);
                    assertThat(none.getLastError()).contains("没有解析记录", "203.0.113.5");
                });
        assertThat(gateway.database.certificate(WRONG).lastAttemptAt).as("没有向证书机构申请过").isNull();

        gateway.resolver.resolvesTo(WRONG, "203.0.113.5");
        issuer.runOnce();
        assertThat(gateway.authority.issued()).as("还没到重新检查的时间").hasSize(1);
        makeWaitingDue();
        issuer.runOnce();
        assertThat(gateway.authority.issued()).containsExactly(READY, WRONG);
        assertThat(statuses().get(1).getState()).isEqualTo(CertificateState.ACTIVE);
        assertThat(statuses().get(1).getLastError()).isNull();
    }

    @Test
    void waitingHasNoCooldownButFailuresDo() {
        issuer.runOnce();
        assertThat(gateway.certificates.countFailures(WRONG)).as("等待解析不算失败").isZero();
        assertThat(gateway.certificateService.retry(1, WRONG).getState()).isEqualTo(CertificateState.PENDING);

        gateway.resolver.resolvesTo(WRONG, "203.0.113.5");
        gateway.authority.unreachable.add(WRONG);
        issuer.runOnce();

        CertificateStatus failed = statuses().get(1);
        assertThat(failed.getState()).isEqualTo(CertificateState.FAILED);
        assertThat(failed.getLastError()).contains("Connection refused");
        assertThat(gateway.certificates.countFailures(WRONG)).isEqualTo(1);
        assertRejected(() -> gateway.certificateService.retry(1, WRONG), Type.CONFLICT, ErrorCode.RETRY_COOLDOWN);
    }

    @Test
    void keepsCertificateWhenDomainMovesAway() {
        issuer.runOnce();
        gateway.resolver.resolvesTo(READY, "198.51.100.9");
        gateway.database.certificates.rows().forEach(row -> row.nextAttemptAt = Instant.now());

        issuer.runOnce();

        assertThat(gateway.authority.issued()).as("解析不对时不续期").hasSize(1);
        assertThat(statuses().getFirst().getState()).isEqualTo(CertificateState.ACTIVE);
        assertThat(statuses().getFirst().getLastError()).contains("198.51.100.9");
        assertThat(gateway.configuration().getCertificates()).extracting(IssuedCertificate::getDomain)
                .containsExactly(READY);
    }

    /**
     * 没有设置公网 IP 时不知道域名应该解析到哪里,直接申请。
     */
    @Test
    void doesNotCheckDnsWithoutPublicIps() {
        GatewayFixture unchecked = gateway.restart(settings -> settings.publicIps());

        unchecked.certificateIssuer.runOnce();

        assertThat(gateway.resolver.queries()).isEmpty();
        assertThat(gateway.authority.issued()).containsExactly(NONE, READY, WRONG);
    }

    /**
     * 只查询这一轮要申请的域名,已经有证书、没到续期时间的不查。
     */
    @Test
    void resolvesOnlyDomainsThatAreDue() {
        issuer.runOnce();
        assertThat(gateway.resolver.queries()).containsExactlyInAnyOrder(READY, WRONG, NONE);

        makeWaitingDue();
        issuer.runOnce();

        assertThat(gateway.resolver.queries()).hasSize(5);
        assertThat(gateway.resolver.queries().subList(3, 5)).containsExactlyInAnyOrder(WRONG, NONE);
    }

    private List<CertificateStatus> statuses() {
        return gateway.certificates.findStatuses(1);
    }

    /**
     * 只让等待解析和失败的证书到重新检查的时间,相当于时间过去了一段,还没到续期的时候。
     */
    private void makeWaitingDue() {
        gateway.database.certificates.where(row -> row.lastError != null)
                .forEach(row -> row.nextAttemptAt = Instant.now());
    }
}
