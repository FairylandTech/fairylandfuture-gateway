package com.fairylandfuture.gateway.interfaces.web.error;

import com.fairylandfuture.gateway.FakeKong.Mode;
import com.fairylandfuture.gateway.IntegrationTest;
import com.fairylandfuture.gateway.common.trace.Trace;
import com.fairylandfuture.gateway.interfaces.web.trace.TraceFilter;
import com.jayway.jsonpath.JsonPath;
import org.assertj.core.api.InstanceOfAssertFactories;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 统一的返回格式。
 */
class ResponseTest extends IntegrationTest {

    /**
     * 检查格式,返回 data。
     */
    private static Object verify(MvcTestResult result, int status, String message) {
        assertThat(result).hasStatus(status).hasContentTypeCompatibleWith(MediaType.APPLICATION_JSON);
        Map<String, Object> body = JsonPath.read(
                new String(result.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8), "$");
        // 成功时的字段与以前相同,出错时增加 errorCode
        assertThat(body).containsOnlyKeys(status < 300 ? List.of("code", "message", "data", "traceId")
                        : List.of("code", "message", "data", "traceId", "errorCode"))
                .containsEntry("code", status)
                .containsEntry("traceId", result.getResponse().getHeader(TraceFilter.HEADER));
        assertThat((String) body.get("message")).isNotBlank().contains(message);
        return body.get("data");
    }

    @Test
    void wrapsSuccess() {
        assertThat(verify(createUpstream("a", "a:80"), 201, "成功")).isInstanceOf(Map.class);
        assertThat(verify(call(HttpMethod.GET, "/api/v1/upstreams/1", null), 200, "成功")).isInstanceOf(Map.class);
        assertThat(verify(call(HttpMethod.GET, "/api/v1/upstreams", null), 200, "成功"))
                .asInstanceOf(InstanceOfAssertFactories.LIST).hasSize(1);
        assertThat(verify(call(HttpMethod.GET, "/api/v1/sites", null), 200, "成功")).isEqualTo(List.of());
    }

    @Test
    void deletingReturnsNoContent() {
        createUpstream("a", "a:80");
        assertThat(call(HttpMethod.DELETE, "/api/v1/upstreams/1", null)).hasStatus(204).bodyText().isEmpty();
    }

    @Test
    void wrapsErrors() {
        createUpstream("a", "a:80");
        assertThat(verify(call(HttpMethod.GET, "/api/v1/sites/9", null), 404, "站点不存在")).isNull();
        assertThat(verify(createUpstream("a", "a:80"), 409, "")).isNull();
        assertThat(verify(createUpstream("Bad Name", "b:80"), 422, "name")).isNull();
        assertThat(verify(callAs("wrong", HttpMethod.GET, "/api/v1/me", null), 401, "API Key")).isNull();
    }

    @Test
    void wrapsErrorsRaisedBySpring() {
        assertThat(verify(call(HttpMethod.POST, "/api/v1/upstreams", "{"), 400, "")).isNull();
        assertThat(verify(call(HttpMethod.GET, "/api/v1/upstreams/x", null), 400, "")).isNull();
        assertThat(verify(call(HttpMethod.GET, "/api/v1/missing", null), 404, "")).isNull();
        assertThat(verify(call(HttpMethod.PATCH, "/api/v1/upstreams", null), 405, "")).isNull();
    }

    @Test
    void errorsHaveStableCodes() {
        createUpstream("a", "a:80");
        createSite("a.example.com", "/", "a");
        assertThat(call(HttpMethod.GET, "/api/v1/sites/9", null)).bodyText().contains("\"errorCode\":\"SITE_NOT_FOUND\"");
        assertThat(createSite("a.example.com", "/", "a")).bodyJson().isLenientlyEqualTo("""
                {"code":409,"data":null,"errorCode":"DOMAIN_CONFLICT","details":{"domains":["a.example.com"]}}""");
        assertThat(createSite("bad_name.com", "/", "a")).bodyJson().isLenientlyEqualTo("""
                {"code":422,"errorCode":"DOMAIN_INVALID","details":{"domains":["bad_name.com"]}}""");
        assertThat(createSite("b.example.com", "/", "missing")).bodyJson().isLenientlyEqualTo("""
                {"code":422,"errorCode":"UPSTREAM_NOT_FOUND","details":{"upstream":"missing"}}""");
        assertThat(call(HttpMethod.POST, "/api/v1/sites", "{bad")).bodyText().contains("\"BAD_REQUEST\"");
        assertThat(call(HttpMethod.POST, "/api/v1/sites", "{}")).bodyText().contains("\"VALIDATION_FAILED\"");
        assertThat(callAs("wrong", HttpMethod.GET, "/api/v1/me", null)).bodyText().contains("\"UNAUTHORIZED\"");
        kong.mode = Mode.ERROR;
        assertThat(createSite("b.example.com", "/", "a")).bodyText().contains("\"KONG_UNAVAILABLE\"");
        kong.mode = Mode.REJECT;
        assertThat(createSite("b.example.com", "/", "a")).bodyText().contains("\"KONG_REJECTED\"");
    }

    @Test
    void internalErrorReturnsTraceId() {
        String id = Trace.newId();
        try (var _ = Trace.start(id)) {
            assertThat(new ApiExceptionHandler().handle(new IllegalStateException("测试")).getBody().getTraceId())
                    .isEqualTo(id);
        }
    }

    @Test
    void plainTextIsNotWrapped() {
        assertThat(mvc.get().uri("/healthz").exchange()).hasStatusOk().bodyText().isEqualTo("ok");
    }
}
