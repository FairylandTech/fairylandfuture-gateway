package com.fairylandfuture.gateway.interfaces.web.trace;

import com.fairylandfuture.gateway.application.contract.result.upstream.UpstreamResult;
import com.fairylandfuture.gateway.common.enums.ErrorCode;
import com.fairylandfuture.gateway.common.exception.DomainException;
import com.fairylandfuture.gateway.common.trace.Trace;
import com.fairylandfuture.gateway.interfaces.WebLayerTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;

/**
 * 日志每行开头的 [trace id] 来自 application.yml 的 logging.pattern.correlation,WebLayerTest 里重复了一份。
 */
@ExtendWith(OutputCaptureExtension.class)
class TraceTest extends WebLayerTest {

    private static final String KONG_ID = "0123456789abcdef0123456789abcdef";
    private static final String SITE = """
            {"name":"测试站点","domains":["a.example.com"],"rules":[{"path":"/","type":"PROXY","upstream":"a"}]}""";

    private static String traceId(MvcTestResult result) {
        return result.getResponse().getHeader(TraceFilter.HEADER);
    }

    /**
     * 包含指定内容的唯一一行日志。
     */
    private static String line(CapturedOutput output, String text) {
        List<String> lines = output.getOut().lines().filter(line -> line.contains(text)).toList();
        assertThat(lines).as(text).hasSize(1);
        return lines.getFirst();
    }

    /**
     * 应用层的日志是在处理请求的过程中写的,那时的 trace id 就是它们带的 id。
     */
    @Test
    void allLogsOfARequestShareTheReturnedTraceId(CapturedOutput output) {
        List<String> duringRequest = new ArrayList<>();
        given(upstreams.create(any(), any())).willAnswer(_ -> {
            duringRequest.add(Trace.currentId());
            return new UpstreamResult(1, "a", List.of("a:80"));
        });
        given(upstreams.list()).willAnswer(_ -> {
            duringRequest.add(Trace.currentId());
            return List.of();
        });

        String first = traceId(call(HttpMethod.POST, "/api/v1/upstreams", "{\"name\":\"a\",\"targets\":[\"a:80\"]}"));
        String second = traceId(call(HttpMethod.GET, "/api/v1/upstreams", null));

        assertThat(first).matches("[0-9a-f]{32}").isNotEqualTo(second);
        assertThat(duringRequest).containsExactly(first, second);
        assertThat(line(output, "POST /api/v1/upstreams 201")).contains("[" + first + "]", "用户 admin", "IP 127.0.0.1");
        assertThat(line(output, "GET /api/v1/upstreams 200")).contains("[" + second + "]");
        assertThat(Trace.currentId()).as("请求结束后清除").isNull();
    }

    @Test
    void usesRequestIdFromKongOnly() {
        assertThat(traceId(me(KONG_ADDRESS, KONG_ID))).isEqualTo(KONG_ID);
        assertThat(traceId(me("172.30.0.1", KONG_ID))).matches("[0-9a-f]{32}").isNotEqualTo(KONG_ID);
        assertThat(traceId(me("127.0.0.1", KONG_ID))).matches("[0-9a-f]{32}").isNotEqualTo(KONG_ID);
        assertThat(traceId(me(KONG_ADDRESS, "不合法"))).matches("[0-9a-f]{32}");
    }

    @Test
    void logsRejectedKeyWithoutRevealingIt(CapturedOutput output) {
        MvcTestResult result = callWithKey("wrong-key-123456", HttpMethod.GET, "/api/v1/me", null);

        assertThat(result).hasStatus(401);
        assertThat(line(output, "API Key 不正确")).contains("[" + traceId(result) + "]");
        assertThat(line(output, "GET /api/v1/me 401")).contains("用户 -");
        assertThat(output.getAll()).doesNotContain("wrong-key-123456");
    }

    /**
     * 应用层把用户填写的内容写进了错误信息,这里是带换行的后端名称。
     */
    @Test
    void userInputCannotForgeLogLines(CapturedOutput output) {
        given(sites.create(any(), any())).willThrow(DomainException.invalid(ErrorCode.UPSTREAM_NOT_FOUND,
                "后端不存在:x\nforged", Map.of("upstream", "x\nforged")));

        assertThat(call(HttpMethod.POST, "/api/v1/sites", SITE)).hasStatus(422);

        assertThat(line(output, "请求被拒绝,UPSTREAM_NOT_FOUND")).contains("x forged");
    }

    @Test
    void healthCheckIsNotLogged(CapturedOutput output) {
        MvcTestResult result = mvc.get().uri("/healthz").exchange();
        assertThat(result).hasStatusOk().headers().containsHeader(TraceFilter.HEADER);
        assertThat(output.getOut()).doesNotContain("/healthz");
    }

    /**
     * 过滤器里的异常到不了 ApiExceptionHandler,等 Tomcat 记录时 trace id 已经清除,所以要在这里先记下来。
     * 之后 Tomcat 把请求转到 /error,见 ErrorResponseControllerTest。
     */
    @Test
    void failuresInFiltersAreLoggedBeforeTheyLeave(CapturedOutput output) {
        IllegalStateException failure = new IllegalStateException("数据库不可用");
        given(authentication.authenticate(any())).willThrow(failure);

        MvcTestResult result = mvc.get().uri("/api/v1/me").header("Authorization", "Bearer x").exchange();

        assertThat(result.getUnresolvedException()).as("原样交给 Tomcat").isSameAs(failure);
        Matcher logged = Pattern.compile("\\[([0-9a-f]{32})]").matcher(line(output, "请求处理出错"));
        assertThat(logged.find()).isTrue();
        assertThat(line(output, "GET /api/v1/me 500")).contains("[" + logged.group(1) + "]");
        assertThat(Trace.currentId()).as("请求结束后清除").isNull();
    }

    private MvcTestResult me(String remoteAddress, String kongRequestId) {
        return request(ADMIN, HttpMethod.GET, "/api/v1/me").header("X-Kong-Request-Id", kongRequestId)
                .with(request -> {
                    request.setRemoteAddr(remoteAddress);
                    return request;
                }).exchange();
    }
}
