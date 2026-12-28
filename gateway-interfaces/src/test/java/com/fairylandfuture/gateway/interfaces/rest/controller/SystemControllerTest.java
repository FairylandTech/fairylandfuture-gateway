package com.fairylandfuture.gateway.interfaces.rest.controller;

import com.fairylandfuture.gateway.application.contract.result.certificate.CertificateResult;
import com.fairylandfuture.gateway.application.contract.result.system.ProxyStatus;
import com.fairylandfuture.gateway.application.contract.result.system.SystemStatus;
import com.fairylandfuture.gateway.common.enums.CertificateState;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;

import java.util.List;

import static org.mockito.BDDMockito.given;

/**
 * 健康检查见 ResponseTest。
 */
class SystemControllerTest extends ControllerTest {

    private static final String STATUS = "/api/v1/system/status";

    private void statusIs(SystemStatus.AdminDomainStatus admin) {
        given(system.status()).willReturn(new SystemStatus(new ProxyStatus(true, false), false,
                "https://acme.example/directory", admin));
    }

    private static String json(String admin) {
        return """
                {"kongReachable":true,"inSync":false,
                "acme":{"enabled":false,"directory":"https://acme.example/directory"},"adminDomain":""" + admin + "}";
    }

    @Test
    void adminDomainIsNullWhenNotSet() {
        statusIs(null);

        assertData(call(HttpMethod.GET, STATUS, null), 200, json("null"));
    }

    @Test
    void certificateIsNullBeforeTheFirstAttempt() {
        statusIs(new SystemStatus.AdminDomainStatus("admin.example.com", List.of(), null));

        assertData(call(HttpMethod.GET, STATUS, null), 200,
                json("{\"domain\":\"admin.example.com\",\"allow\":[],\"certificate\":null}"));
    }

    @Test
    void describesTheAdminDomainAndItsCertificate() {
        statusIs(new SystemStatus.AdminDomainStatus("admin.example.com", List.of("10.0.0.0/8"),
                new CertificateResult("admin.example.com", CertificateState.FAILED, null, UPDATED, "超时")));

        assertData(call(HttpMethod.GET, STATUS, null), 200, json("""
                {"domain":"admin.example.com","allow":["10.0.0.0/8"],"certificate":{"domain":"admin.example.com",\
                "state":"FAILED","expiresAt":null,"nextAttemptAt":"2026-02-03T04:05:06Z","lastError":"超时"}}"""));
    }
}
