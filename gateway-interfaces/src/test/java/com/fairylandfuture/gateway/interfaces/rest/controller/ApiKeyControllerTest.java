package com.fairylandfuture.gateway.interfaces.rest.controller;

import com.fairylandfuture.gateway.application.contract.result.user.CreatedApiKey;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * 列表、删除和当前用户的内容见 AccessTest。
 */
class ApiKeyControllerTest extends ControllerTest {

    private static final String KEYS = "/api/v1/api-keys";

    @Test
    void keysWithoutExpiryReturnNull() {
        given(apiKeys.create(same(ADMIN), eq(1L), eq("ci"), isNull()))
                .willReturn(new CreatedApiKey(5, "ci", "gwk_full", null));

        assertData(call(HttpMethod.POST, KEYS, "{\"name\":\"ci\"}"), 201, """
                {"id":5,"name":"ci","key":"gwk_full","expiresAt":null}""");
    }

    @Test
    void rejectsInvalidRequests() {
        assertInvalid(HttpMethod.POST, KEYS, "{}", "name");
        assertInvalid(HttpMethod.POST, KEYS, "{\"name\":\" \"}", "name");
        assertInvalid(HttpMethod.POST, KEYS, "{\"name\":\"" + "a".repeat(101) + "\"}", "name");
        assertBadRequest(HttpMethod.POST, KEYS, "{\"name\":\"a\",\"expiresAt\":\"tomorrow\"}");
        assertBadRequest(HttpMethod.POST, KEYS, "{\"name\":\"a\",\"userId\":2}");
        assertBadRequest(HttpMethod.DELETE, KEYS + "/abc", null);
        verifyNoInteractions(apiKeys);
    }
}
