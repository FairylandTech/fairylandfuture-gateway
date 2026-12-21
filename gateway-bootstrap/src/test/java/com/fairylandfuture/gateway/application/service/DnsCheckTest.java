package com.fairylandfuture.gateway.application.service;

import com.fairylandfuture.gateway.IntegrationTest;
import com.fairylandfuture.gateway.common.enums.CertificateState;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.CertificateStatus;
import com.fairylandfuture.gateway.domain.port.DomainResolver;
import com.fairylandfuture.gateway.domain.repository.CertificateRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import java.net.InetAddress;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.Mockito.when;

/**
 * 设置了公网 IP 时,域名解析正确后才申请证书。
 */
@TestPropertySource(properties = "gateway.public-ips=203.0.113.5")
class DnsCheckTest extends IntegrationTest {

    @Autowired
    CertificateIssuer worker;
    @Autowired
    CertificateRepository certificates;
    @MockitoBean
    DomainResolver resolver;

    @BeforeEach
    void createSites() {
        createUpstream("a", "a:80");
        createSite("ready.example.com\",\"wrong.example.com\",\"none.example.com", "/", "a");
        resolvesTo("ready.example.com", "203.0.113.5");
        resolvesTo("wrong.example.com", "198.51.100.9");
        resolvesTo("none.example.com");
    }

    private void resolvesTo(String domain, String... ips) {
        when(resolver.resolve(domain)).thenReturn(List.of(ips).stream().map(InetAddress::ofLiteral).toList());
    }

    private void makeDue() {
        jdbc.sql("update certificates set next_attempt_at = now() where last_error is not null").update();
    }

    @Test
    void waitsUntilDomainPointsHere() {
        worker.runOnce();
        assertThat(acme.issued).isEqualTo(1);
        assertThat(certificates.findStatuses(1)).satisfiesExactly(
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

        resolvesTo("wrong.example.com", "203.0.113.5");
        worker.runOnce();
        assertThat(acme.issued).as("还没到重新检查的时间").isEqualTo(1);
        makeDue();
        worker.runOnce();
        assertThat(acme.issued).isEqualTo(2);
        assertThat(certificates.findStatuses(1).get(1).getLastError()).isNull();
    }

    @Test
    void waitingHasNoCooldownButFailuresDo() {
        worker.runOnce();
        assertThat(certificates.countFailures("wrong.example.com")).isZero();
        assertThat(retryWrong()).hasStatusOk();

        resolvesTo("wrong.example.com", "203.0.113.5");
        acme.unreachable.add("wrong.example.com");
        worker.runOnce();
        CertificateStatus failed = certificates.findStatuses(1).get(1);
        assertThat(failed.getState()).isEqualTo(CertificateState.FAILED);
        assertThat(failed.getLastError()).contains("Connection refused");
        assertThat(retryWrong()).hasStatus(409);
    }

    @Test
    void keepsCertificateWhenDomainMovesAway() {
        worker.runOnce();
        resolvesTo("ready.example.com", "198.51.100.9");
        jdbc.sql("update certificates set next_attempt_at = now()").update();
        worker.runOnce();
        assertThat(certificates.findStatuses(1).getFirst().getState()).isEqualTo(CertificateState.ACTIVE);
        assertThat(certificates.findStatuses(1).getFirst().getLastError()).contains("198.51.100.9");
        assertThat(kong.config).contains("certificates:");
    }

    private MvcTestResult retryWrong() {
        return call(HttpMethod.POST, "/api/v1/sites/1/certificates/wrong.example.com/retry", null);
    }
}
