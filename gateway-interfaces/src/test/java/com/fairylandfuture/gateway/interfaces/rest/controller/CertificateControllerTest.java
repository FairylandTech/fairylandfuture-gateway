package com.fairylandfuture.gateway.interfaces.rest.controller;

import com.fairylandfuture.gateway.application.contract.command.CertificateQuery;
import com.fairylandfuture.gateway.application.contract.result.certificate.CertificateResult;
import com.fairylandfuture.gateway.application.contract.result.certificate.SiteCertificateResult;
import com.fairylandfuture.gateway.common.enums.CertificateState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpMethod;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class CertificateControllerTest extends ControllerTest {

    private static final CertificateResult ACTIVE = new CertificateResult("a.example.com", CertificateState.ACTIVE,
            UPDATED, CREATED, "续期失败");
    private static final String ACTIVE_JSON = """
            {"domain":"a.example.com","state":"ACTIVE","expiresAt":"2026-02-03T04:05:06Z",
            "nextAttemptAt":"2026-01-02T03:04:05Z","lastError":"续期失败"}""";
    private static final CertificateResult PENDING = new CertificateResult("b.example.com", CertificateState.PENDING,
            null, null, null);
    private static final String PENDING_JSON = """
            {"domain":"b.example.com","state":"PENDING","expiresAt":null,"nextAttemptAt":null,"lastError":null}""";

    private CertificateQuery searched(String query) {
        assertThat(call(HttpMethod.GET, "/api/v1/certificates" + query, null)).hasStatusOk();
        ArgumentCaptor<CertificateQuery> captor = ArgumentCaptor.forClass(CertificateQuery.class);
        verify(certificates).search(same(ADMIN), captor.capture());
        return captor.getValue();
    }

    @Test
    void searchesWithDefaults() {
        assertThat(searched("")).usingRecursiveComparison().isEqualTo(
                CertificateQuery.builder().attention(false).before(Long.MAX_VALUE).limit(100).build());
    }

    /**
     * 超出上限的条数由应用层处理,这里原样传递。
     */
    @Test
    void passesEveryQueryParameter() {
        assertThat(searched("?state=FAILED&attention=true&q=Ex&before=10&limit=501")).usingRecursiveComparison()
                .isEqualTo(CertificateQuery.builder().state(CertificateState.FAILED).attention(true).keyword("Ex")
                        .before(10).limit(501).build());
    }

    @Test
    void returnsCertificatesWithTheirSites() {
        given(certificates.search(same(ADMIN), any())).willReturn(List.of(new SiteCertificateResult(12, 3, "官网",
                "alice", "a.example.com", CertificateState.EXPIRED, null, null, null)));

        assertData(call(HttpMethod.GET, "/api/v1/certificates", null), 200, """
                [{"id":12,"siteId":3,"siteName":"官网","owner":"alice","domain":"a.example.com","state":"EXPIRED",
                "expiresAt":null,"nextAttemptAt":null,"lastError":null}]""");
    }

    @Test
    void listsTheCertificatesOfASite() {
        given(certificates.list(3)).willReturn(List.of(ACTIVE, PENDING));

        assertData(call(HttpMethod.GET, "/api/v1/sites/3/certificates", null), 200,
                "[" + ACTIVE_JSON + "," + PENDING_JSON + "]");
    }

    @Test
    void retriesAllFailedCertificatesOfASite() {
        given(certificates.retry(3)).willReturn(List.of(PENDING));

        assertData(call(HttpMethod.POST, "/api/v1/sites/3/certificates/retry", null), 200, "[" + PENDING_JSON + "]");
    }

    @Test
    void retriesOneDomainAsWritten() {
        given(certificates.retry(3, "B.example.com")).willReturn(PENDING);

        assertData(call(HttpMethod.POST, "/api/v1/sites/3/certificates/B.example.com/retry", null), 200,
                PENDING_JSON);
    }

    @Test
    void retriesTheAdminDomain() {
        given(certificates.retryAdminDomain()).willReturn(ACTIVE);

        assertData(call(HttpMethod.POST, "/api/v1/system/certificate/retry", null), 200, ACTIVE_JSON);
    }

    @ParameterizedTest
    @ValueSource(strings = {"state=UNKNOWN", "attention=maybe", "before=x", "limit=many"})
    void rejectsParametersOfTheWrongType(String query) {
        assertBadRequest(HttpMethod.GET, "/api/v1/certificates?" + query, null);
        verifyNoInteractions(certificates);
    }
}
