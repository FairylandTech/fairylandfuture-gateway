package com.fairylandfuture.gateway.interfaces.web.error;

import com.fairylandfuture.gateway.application.contract.result.upstream.UpstreamResult;
import com.fairylandfuture.gateway.common.enums.ErrorCode;
import com.fairylandfuture.gateway.common.exception.DomainException;
import com.fairylandfuture.gateway.common.exception.ProxyRejectedException;
import com.fairylandfuture.gateway.common.exception.ProxyUnavailableException;
import com.fairylandfuture.gateway.interfaces.WebLayerTest;
import com.fairylandfuture.gateway.interfaces.web.trace.TraceFilter;
import org.assertj.core.api.InstanceOfAssertFactories;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * 统一的返回格式。出什么错由应用层决定,这里只验证每种错误返回成什么样。
 */
class ResponseTest extends WebLayerTest {

    private static final String UPSTREAM = """
            {"name":"a","targets":["a:80"]}""";
    private static final String SITE = """
            {"name":"测试站点","domains":["a.example.com"],"rules":[{"path":"/","type":"PROXY","upstream":"a"}]}""";

    /**
     * 检查格式,返回 data。
     */
    private static Object unwrap(MvcTestResult result, int status, String message) {
        assertThat(result).hasStatus(status).hasContentTypeCompatibleWith(MediaType.APPLICATION_JSON);
        Map<String, Object> body = read(result, "$");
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
        UpstreamResult upstream = new UpstreamResult(1, "a", List.of("a:80"));
        given(upstreams.create("a", List.of("a:80"))).willReturn(upstream);
        given(upstreams.get(1)).willReturn(upstream);
        given(upstreams.list()).willReturn(List.of(upstream));

        assertThat(unwrap(call(HttpMethod.POST, "/api/v1/upstreams", UPSTREAM), 201, "成功")).isInstanceOf(Map.class);
        assertThat(unwrap(call(HttpMethod.GET, "/api/v1/upstreams/1", null), 200, "成功")).isInstanceOf(Map.class);
        assertThat(unwrap(call(HttpMethod.GET, "/api/v1/upstreams", null), 200, "成功"))
                .asInstanceOf(InstanceOfAssertFactories.LIST).hasSize(1);
        assertThat(unwrap(call(HttpMethod.GET, "/api/v1/sites", null), 200, "成功")).isEqualTo(List.of());
    }

    @Test
    void deletingReturnsNoContent() {
        assertThat(call(HttpMethod.DELETE, "/api/v1/upstreams/1", null)).hasStatus(204).bodyText().isEmpty();
        verify(upstreams).delete(1);
    }

    @Test
    void wrapsErrors() {
        given(sites.get(9)).willThrow(DomainException.siteNotFound(9L));
        given(upstreams.create(any(), any())).willThrow(DomainException.conflict("后端 a 已经存在"));

        assertThat(unwrap(call(HttpMethod.GET, "/api/v1/sites/9", null), 404, "站点不存在")).isNull();
        assertThat(unwrap(call(HttpMethod.POST, "/api/v1/upstreams", UPSTREAM), 409, "后端 a 已经存在")).isNull();
        assertThat(unwrap(call(HttpMethod.POST, "/api/v1/upstreams", UPSTREAM.replace("\"a\"", "\"Bad Name\"")),
                422, "name")).isNull();
        assertThat(unwrap(callWithKey("wrong", HttpMethod.GET, "/api/v1/me", null), 401, "API Key")).isNull();
    }

    @Test
    void wrapsErrorsRaisedBySpring() {
        assertThat(unwrap(call(HttpMethod.POST, "/api/v1/upstreams", "{"), 400, "")).isNull();
        assertThat(unwrap(call(HttpMethod.GET, "/api/v1/upstreams/x", null), 400, "")).isNull();
        assertThat(unwrap(call(HttpMethod.GET, "/api/v1/missing", null), 404, "")).isNull();
        assertThat(unwrap(call(HttpMethod.PATCH, "/api/v1/upstreams", null), 405, "")).isNull();
        verifyNoInteractions(upstreams);
    }

    @Test
    void errorsHaveStableCodes() {
        given(sites.get(9)).willThrow(DomainException.siteNotFound(9L));
        assertThat(call(HttpMethod.GET, "/api/v1/sites/9", null)).bodyText()
                .contains("\"errorCode\":\"SITE_NOT_FOUND\"");

        // 应用层给出的错误码和详情原样返回
        assertThat(createSiteFailingWith(DomainException.conflict(ErrorCode.DOMAIN_CONFLICT, "域名已被占用",
                Map.of("domains", List.of("a.example.com"))))).bodyJson().isLenientlyEqualTo("""
                {"code":409,"data":null,"errorCode":"DOMAIN_CONFLICT","details":{"domains":["a.example.com"]}}""");
        assertThat(createSiteFailingWith(DomainException.invalid(ErrorCode.DOMAIN_INVALID, "域名格式不正确",
                Map.of("domains", List.of("bad_name.com"))))).bodyJson().isLenientlyEqualTo("""
                {"code":422,"errorCode":"DOMAIN_INVALID","details":{"domains":["bad_name.com"]}}""");
        assertThat(createSiteFailingWith(DomainException.invalid(ErrorCode.UPSTREAM_NOT_FOUND, "后端不存在",
                Map.of("upstream", "missing")))).bodyJson().isLenientlyEqualTo("""
                {"code":422,"errorCode":"UPSTREAM_NOT_FOUND","details":{"upstream":"missing"}}""");

        assertThat(call(HttpMethod.POST, "/api/v1/sites", "{bad")).hasStatus(400).bodyText()
                .contains("\"BAD_REQUEST\"");
        assertThat(call(HttpMethod.POST, "/api/v1/sites", "{}")).hasStatus(422).bodyText()
                .contains("\"VALIDATION_FAILED\"");
        assertThat(callWithKey("wrong", HttpMethod.GET, "/api/v1/me", null)).bodyText().contains("\"UNAUTHORIZED\"");

        assertThat(createSiteFailingWith(new ProxyUnavailableException("连接超时", new IOException("timeout"))))
                .hasStatus(503).bodyText().contains("\"KONG_UNAVAILABLE\"");
        assertThat(createSiteFailingWith(new ProxyRejectedException("schema violation")))
                .hasStatus(422).bodyText().contains("\"KONG_REJECTED\"", "schema violation");
    }

    /**
     * 没有预料到的异常可能带有内部信息,不能返回给调用方。
     */
    @Test
    void unexpectedErrorsHideTheCause() {
        given(upstreams.list()).willThrow(new IllegalStateException("jdbc:postgresql://db/gateway 连接失败"));

        MvcTestResult result = call(HttpMethod.GET, "/api/v1/upstreams", null);

        assertThat(unwrap(result, 500, ApiExceptionHandler.INTERNAL_ERROR)).isNull();
        assertThat(text(result)).contains("\"INTERNAL_ERROR\"").doesNotContain("jdbc", "IllegalStateException");
    }

    @Test
    void plainTextIsNotWrapped() {
        assertThat(mvc.get().uri("/healthz").exchange()).hasStatusOk().bodyText().isEqualTo("ok");
    }

    private MvcTestResult createSiteFailingWith(RuntimeException failure) {
        willThrow(failure).given(sites).create(any(), any());
        return call(HttpMethod.POST, "/api/v1/sites", SITE);
    }
}
