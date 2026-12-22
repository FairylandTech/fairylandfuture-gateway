package com.fairylandfuture.gateway.interfaces.rest.controller;

import com.fairylandfuture.gateway.application.contract.result.upstream.UpstreamResult;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;

import java.util.Collections;
import java.util.List;

import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class UpstreamControllerTest extends ControllerTest {

    private static final String UPSTREAMS = "/api/v1/upstreams";
    private static final List<String> TARGETS = List.of("web-b:8080", "web-a:8080");
    private static final String BODY = """
            {"name":"order-api","targets":["web-b:8080","web-a:8080"]}""";
    private static final UpstreamResult UPSTREAM = new UpstreamResult(7, "order-api", TARGETS);
    private static final String JSON = """
            {"id":7,"name":"order-api","targets":["web-b:8080","web-a:8080"]}""";

    @Test
    void listsAndGetsUpstreams() {
        given(upstreams.list()).willReturn(List.of(UPSTREAM));
        given(upstreams.get(7)).willReturn(UPSTREAM);

        assertData(call(HttpMethod.GET, UPSTREAMS, null), 200, "[" + JSON + "]");
        assertData(call(HttpMethod.GET, UPSTREAMS + "/7", null), 200, JSON);
    }

    @Test
    void createsAnUpstream() {
        given(upstreams.create("order-api", TARGETS)).willReturn(UPSTREAM);

        assertData(call(HttpMethod.POST, UPSTREAMS, BODY), 201, JSON);
    }

    @Test
    void updatesAnUpstream() {
        given(upstreams.update(7, "order-api", TARGETS)).willReturn(UPSTREAM);

        assertData(call(HttpMethod.PUT, UPSTREAMS + "/7", BODY), 200, JSON);
    }

    @Test
    void deletesAnUpstream() {
        assertNoContent(call(HttpMethod.DELETE, UPSTREAMS + "/7", null));

        verify(upstreams).delete(7);
    }

    @Test
    void rejectsInvalidRequests() {
        String tooMany = "[" + String.join(",", Collections.nCopies(33, "\"a:80\"")) + "]";
        for (String uri : List.of(UPSTREAMS, UPSTREAMS + "/7")) {
            HttpMethod method = uri.equals(UPSTREAMS) ? HttpMethod.POST : HttpMethod.PUT;
            assertInvalid(method, uri, "{\"targets\":[\"a:80\"]}", "name");
            for (String name : List.of("", "Bad", "-a", "a_b", "a".repeat(64))) {
                assertInvalid(method, uri, "{\"name\":\"" + name + "\",\"targets\":[\"a:80\"]}", "name");
            }
            assertInvalid(method, uri, "{\"name\":\"a\"}", "targets");
            assertInvalid(method, uri, "{\"name\":\"a\",\"targets\":[]}", "targets");
            assertInvalid(method, uri, "{\"name\":\"a\",\"targets\":" + tooMany + "}", "targets");
            assertBadRequest(method, uri, "{\"name\":\"a\",\"targets\":[\"a:80\"],\"id\":1}");
        }
        assertBadRequest(HttpMethod.GET, UPSTREAMS + "/abc", null);
        verifyNoInteractions(upstreams);
    }
}
