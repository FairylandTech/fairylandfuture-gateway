package com.fairylandfuture.gateway.interfaces.rest.controller;

import com.fairylandfuture.gateway.application.contract.result.site.DomainBindResult;
import com.fairylandfuture.gateway.application.contract.result.site.SiteResult;
import com.fairylandfuture.gateway.common.enums.DomainBindStatus;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;

import java.util.Collections;
import java.util.List;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class SiteHostControllerTest extends ControllerTest {

    private static final String DOMAINS = "/api/v1/sites/1/domains";

    private static String domains(int count) {
        return "[" + String.join(",", Collections.nCopies(count, "\"a.example.com\"")) + "]";
    }

    /**
     * 域名原样交给应用层,格式不对的也不在这里拒绝,否则整个请求都会失败。
     */
    @Test
    void addsDomainsAndReportsEachResult() {
        List<String> inputs = List.of("New.example.com", "bad_name", "例子.中国", "");
        given(siteHosts.add(1, inputs)).willReturn(List.of(
                new DomainBindResult("New.example.com", "new.example.com", DomainBindStatus.ADDED, null),
                new DomainBindResult("bad_name", null, DomainBindStatus.INVALID, "域名格式不正确:bad_name"),
                new DomainBindResult("例子.中国", "xn--fsqu00a.xn--fiqs8s", DomainBindStatus.EXISTS, "域名已在本站点"),
                new DomainBindResult("", null, DomainBindStatus.CONFLICT, "域名已被其他站点占用")));

        assertData(call(HttpMethod.POST, DOMAINS, """
                {"domains":["New.example.com","bad_name","例子.中国",""]}"""), 200, """
                [{"input":"New.example.com","domain":"new.example.com","status":"added","message":null},
                {"input":"bad_name","domain":null,"status":"invalid","message":"域名格式不正确:bad_name"},
                {"input":"例子.中国","domain":"xn--fsqu00a.xn--fiqs8s","status":"exists","message":"域名已在本站点"},
                {"input":"","domain":null,"status":"conflict","message":"域名已被其他站点占用"}]""");
    }

    @Test
    void removesTheDomainAsWritten() {
        assertNoContent(call(HttpMethod.DELETE, DOMAINS + "/A.example.com", null));

        // 最后一段里的点是域名的一部分,不能当作扩展名截掉
        verify(siteHosts).remove(1, "A.example.com");
    }

    @Test
    void movesDomainsAndReturnsTheTargetSite() {
        given(siteHosts.move(same(ADMIN), eq(1L), eq(2L),
                eq(List.of("b.example.com", "A.example.com"))))
                .willReturn(new SiteResult(2, "目标", "alice", List.of("b.example.com", "a.example.com"), false,
                        List.of(), List.of(), List.of(), 4, "order-1", CREATED, UPDATED));

        assertData(call(HttpMethod.POST, DOMAINS + "/move", """
                {"targetSiteId":2,"domains":["b.example.com","A.example.com"]}"""), 200, """
                {"id":2,"name":"目标","owner":"alice","domains":["b.example.com","a.example.com"],"forceHttps":false,
                "ipAllow":[],"ipDeny":[],"rules":[],"currentRelease":4,"externalRef":"order-1",
                "createdAt":"2026-01-02T03:04:05Z","updatedAt":"2026-02-03T04:05:06Z"}""");
    }

    @Test
    void rejectsInvalidRequests() {
        assertInvalid(HttpMethod.POST, DOMAINS, "{}", "domains");
        assertInvalid(HttpMethod.POST, DOMAINS, "{\"domains\":[]}", "domains");
        assertInvalid(HttpMethod.POST, DOMAINS, "{\"domains\":" + domains(1001) + "}", "domains");
        assertInvalid(HttpMethod.POST, DOMAINS + "/move", "{\"domains\":[\"a\"]}", "targetSiteId");
        assertInvalid(HttpMethod.POST, DOMAINS + "/move", "{\"targetSiteId\":2,\"domains\":[]}", "domains");
        assertInvalid(HttpMethod.POST, DOMAINS + "/move",
                "{\"targetSiteId\":2,\"domains\":" + domains(1001) + "}", "domains");
        assertBadRequest(HttpMethod.POST, DOMAINS, "{\"domains\":[\"a\"],\"domain\":\"a\"}");
        assertBadRequest(HttpMethod.POST, DOMAINS + "/move", "{\"targetSiteId\":\"x\",\"domains\":[\"a\"]}");
        assertBadRequest(HttpMethod.POST, DOMAINS + "/move", "{\"targetSiteId\":2,\"domains\":[\"a\"],\"from\":1}");
        verifyNoInteractions(siteHosts);
    }
}
