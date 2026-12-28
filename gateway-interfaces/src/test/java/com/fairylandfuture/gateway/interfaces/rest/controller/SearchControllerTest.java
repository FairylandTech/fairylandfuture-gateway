package com.fairylandfuture.gateway.interfaces.rest.controller;

import com.fairylandfuture.gateway.application.contract.result.search.SearchResult;
import com.fairylandfuture.gateway.application.contract.result.user.UserResult;
import com.fairylandfuture.gateway.common.enums.UserRole;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class SearchControllerTest extends ControllerTest {

    private static final SearchResult EMPTY = new SearchResult(new SearchResult.Group<>(List.of(), false),
            new SearchResult.Group<>(List.of(), false), null);

    /**
     * 去掉首尾空格、长度和 limit 的范围都由应用层处理,这里原样传递。
     */
    @Test
    void passesTheKeywordAndLimit() {
        given(search.search(same(ADMIN), any(), anyInt())).willReturn(EMPTY);

        assertThat(call(HttpMethod.GET, "/api/v1/search?q= 订单%_ &limit=100", null)).hasStatusOk();
        assertThat(call(HttpMethod.GET, "/api/v1/search?q=", null)).hasStatusOk();

        verify(search).search(ADMIN, " 订单%_ ", 100);
        verify(search).search(ADMIN, "", 5);
    }

    @Test
    void returnsEveryGroup() {
        given(search.search(same(ADMIN), any(), anyInt())).willReturn(new SearchResult(
                new SearchResult.Group<>(List.of(new SearchResult.SiteHit(1, "Blog", "admin", null, 3, null, 0),
                        new SearchResult.SiteHit(4, "Shop", "alice", "order-1", 5, "o.example.com", 2)),
                        true),
                new SearchResult.Group<>(List.of(new SearchResult.UpstreamHit(2, "orders",
                        List.of("a:80", "b:90"), "b:90")), false),
                new SearchResult.Group<>(List.of(new UserResult(3, "bob", UserRole.USER, true, CREATED)), true)));

        assertData(call(HttpMethod.GET, "/api/v1/search?q=o", null), 200, """
                {"sites":{"items":[{"id":1,"name":"Blog","owner":"admin","externalRef":null,"domainCount":3,
                "matchedDomain":null,"matchedDomainCount":0},
                {"id":4,"name":"Shop","owner":"alice","externalRef":"order-1","domainCount":5,
                "matchedDomain":"o.example.com","matchedDomainCount":2}],"hasMore":true},
                "upstreams":{"items":[{"id":2,"name":"orders","targets":["a:80","b:90"],"matchedTarget":"b:90"}],
                "hasMore":false},
                "users":{"items":[{"id":3,"name":"bob","role":"USER","enabled":true,
                "createdAt":"2026-01-02T03:04:05Z"}],"hasMore":true}}""");
    }

    @Test
    void requiresAKeywordAndANumericLimit() {
        assertBadRequest(HttpMethod.GET, "/api/v1/search", null);
        assertBadRequest(HttpMethod.GET, "/api/v1/search?q=a&limit=many", null);
        verifyNoInteractions(search);
    }
}
