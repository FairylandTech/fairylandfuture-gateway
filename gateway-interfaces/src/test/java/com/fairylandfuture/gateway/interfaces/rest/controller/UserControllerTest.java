package com.fairylandfuture.gateway.interfaces.rest.controller;

import com.fairylandfuture.gateway.application.contract.result.user.ApiKeyResult;
import com.fairylandfuture.gateway.application.contract.result.user.CreatedApiKey;
import com.fairylandfuture.gateway.application.contract.result.user.UserResult;
import com.fairylandfuture.gateway.common.enums.UserRole;
import com.fairylandfuture.gateway.common.exception.DomainException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class UserControllerTest extends ControllerTest {

    private static final String USERS = "/api/v1/users";
    private static final UserResult ALICE = new UserResult(2, "alice", UserRole.USER, false, CREATED);
    private static final String ALICE_JSON = """
            {"id":2,"name":"alice","role":"USER","enabled":false,"createdAt":"2026-01-02T03:04:05Z"}""";

    @Test
    void listsAndGetsUsers() {
        given(users.list()).willReturn(List.of(ALICE));
        given(users.get(2)).willReturn(ALICE);

        assertData(call(HttpMethod.GET, USERS, null), 200, "[" + ALICE_JSON + "]");
        assertData(call(HttpMethod.GET, USERS + "/2", null), 200, ALICE_JSON);
    }

    @Test
    void createsAUser() {
        given(users.create("a.l_i-ce", UserRole.ADMIN)).willReturn(ALICE);

        assertData(call(HttpMethod.POST, USERS, "{\"name\":\"a.l_i-ce\",\"role\":\"ADMIN\"}"), 201, ALICE_JSON);
    }

    @Test
    void changesRoleAndState() {
        given(users.update(2, UserRole.USER, false)).willReturn(ALICE);

        assertData(call(HttpMethod.PUT, USERS + "/2", "{\"role\":\"USER\",\"enabled\":false}"), 200, ALICE_JSON);
    }

    @Test
    void deletesAUser() {
        assertNoContent(call(HttpMethod.DELETE, USERS + "/2", null));

        verify(users).delete(2);
    }

    @Test
    void listsTheKeysOfAUser() {
        given(users.get(2)).willReturn(ALICE);
        given(apiKeys.list(2)).willReturn(List.of(new ApiKeyResult(5, "ci", "gwk_012345", CREATED, null, UPDATED)));

        assertData(call(HttpMethod.GET, USERS + "/2/api-keys", null), 200, """
                [{"id":5,"name":"ci","prefix":"gwk_012345","createdAt":"2026-01-02T03:04:05Z","expiresAt":null,
                "lastUsedAt":"2026-02-03T04:05:06Z"}]""");
    }

    /**
     * 调用方用于限制有效期,密钥归属路径里的用户,两者不能混淆。
     */
    @Test
    void createsAKeyForAnotherUser() {
        given(users.get(2)).willReturn(ALICE);
        given(apiKeys.create(same(ADMIN), eq(2L), eq("ci"),
                eq(UPDATED)))
                .willReturn(new CreatedApiKey(5, "ci", "gwk_full", UPDATED));

        assertData(call(HttpMethod.POST, USERS + "/2/api-keys",
                "{\"name\":\"ci\",\"expiresAt\":\"2026-02-03T04:05:06Z\"}"), 201, """
                {"id":5,"name":"ci","key":"gwk_full","expiresAt":"2026-02-03T04:05:06Z"}""");
    }

    /**
     * 密钥服务对不存在的用户只会返回空列表,所以控制器要先查用户。
     */
    @Test
    void keysOfAMissingUserAreNotFound() {
        given(users.get(99)).willThrow(DomainException.notFound("用户不存在:99"));

        assertThat(call(HttpMethod.GET, USERS + "/99/api-keys", null)).hasStatus(404);
        assertThat(call(HttpMethod.POST, USERS + "/99/api-keys", "{\"name\":\"ci\"}")).hasStatus(404);
        verifyNoInteractions(apiKeys);
    }

    @Test
    void rejectsInvalidRequests() {
        assertInvalid(HttpMethod.POST, USERS, "{\"role\":\"USER\"}", "name");
        assertInvalid(HttpMethod.POST, USERS, "{\"name\":\"a\"}", "role");
        assertInvalid(HttpMethod.POST, USERS, "{\"name\":\"" + "a".repeat(64) + "\",\"role\":\"USER\"}", "name");
        assertInvalid(HttpMethod.PUT, USERS + "/2", "{\"enabled\":true}", "role");
        // 漏传 enabled 不能当作停用
        assertInvalid(HttpMethod.PUT, USERS + "/2", "{\"role\":\"USER\"}", "enabled");
        assertInvalid(HttpMethod.POST, USERS + "/2/api-keys", "{}", "name");
        assertBadRequest(HttpMethod.POST, USERS, "{\"name\":\"a\",\"role\":\"USER\",\"enabled\":true}");
        assertBadRequest(HttpMethod.PUT, USERS + "/2", "{\"role\":\"USER\",\"enabled\":true,\"name\":\"b\"}");
        assertBadRequest(HttpMethod.GET, USERS + "/abc", null);
        verifyNoInteractions(users, apiKeys);
    }
}
