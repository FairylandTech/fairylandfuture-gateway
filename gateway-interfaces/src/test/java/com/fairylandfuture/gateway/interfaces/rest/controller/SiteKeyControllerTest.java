package com.fairylandfuture.gateway.interfaces.rest.controller;

import com.fairylandfuture.gateway.application.contract.result.site.CreatedSiteKey;
import com.fairylandfuture.gateway.application.contract.result.site.SiteKeyResult;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;

import java.util.List;

import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class SiteKeyControllerTest extends ControllerTest {

    private static final String KEYS = "/api/v1/sites/1/keys";

    @Test
    void listsKeysWithoutTheSecret() {
        given(siteKeys.list(1)).willReturn(List.of(new SiteKeyResult(4, "ci", "sk_01234", CREATED)));

        assertData(call(HttpMethod.GET, KEYS, null), 200, """
                [{"id":4,"name":"ci","prefix":"sk_01234","createdAt":"2026-01-02T03:04:05Z"}]""");
    }

    @Test
    void createsAKeyAndReturnsItOnce() {
        given(siteKeys.create(1, "手机客户端")).willReturn(new CreatedSiteKey(4, "手机客户端", "sk_full"));

        assertData(call(HttpMethod.POST, KEYS, "{\"name\":\"手机客户端\"}"), 201, """
                {"id":4,"name":"手机客户端","key":"sk_full"}""");
    }

    @Test
    void deletesTheKeyOfTheSite() {
        assertNoContent(call(HttpMethod.DELETE, "/api/v1/sites/3/keys/4", null));

        verify(siteKeys).delete(3, 4);
    }

    @Test
    void rejectsInvalidRequests() {
        assertInvalid(HttpMethod.POST, KEYS, "{}", "name");
        assertInvalid(HttpMethod.POST, KEYS, "{\"name\":\" \"}", "name");
        assertInvalid(HttpMethod.POST, KEYS, "{\"name\":\"" + "a".repeat(101) + "\"}", "name");
        assertBadRequest(HttpMethod.POST, KEYS, "{\"name\":\"a\",\"key\":\"mine\"}");
        assertBadRequest(HttpMethod.DELETE, KEYS + "/abc", null);
        verifyNoInteractions(siteKeys);
    }
}
