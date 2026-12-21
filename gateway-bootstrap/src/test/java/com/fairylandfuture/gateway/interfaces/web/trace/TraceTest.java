package com.fairylandfuture.gateway.interfaces.web.trace;

import com.fairylandfuture.gateway.IntegrationTest;
import com.fairylandfuture.gateway.application.service.CertificateIssuer;
import com.fairylandfuture.gateway.common.trace.Trace;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import java.time.Duration;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

@ExtendWith(OutputCaptureExtension.class)
class TraceTest extends IntegrationTest {

    private static final String KONG_ID = "0123456789abcdef0123456789abcdef";

    @Autowired
    private CertificateIssuer issuer;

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

    @Test
    void allLogsOfARequestShareTheReturnedTraceId(CapturedOutput output) {
        String first = traceId(createUpstream("a", "a:80"));
        String second = traceId(createSite("a.example.com", "/", "a"));

        assertThat(first).matches("[0-9a-f]{32}").isNotEqualTo(second);
        assertThat(line(output, "后端 1 已创建")).contains("[" + first + "]");
        assertThat(line(output, "POST /api/v1/upstreams 201")).contains("[" + first + "]", "用户 admin", "IP 127.0.0.1");
        assertThat(line(output, "站点 1 已创建")).contains("[" + second + "]");
        assertThat(Trace.currentId()).as("请求结束后清除").isNull();
    }

    @Test
    void usesRequestIdFromKongOnly() {
        assertThat(traceId(me("127.0.0.1", KONG_ID))).isEqualTo(KONG_ID);
        assertThat(traceId(me("172.30.0.1", KONG_ID))).matches("[0-9a-f]{32}").isNotEqualTo(KONG_ID);
        assertThat(traceId(me("127.0.0.1", "不合法"))).matches("[0-9a-f]{32}");
    }

    @Test
    void logsRejectedKeyWithoutRevealingIt(CapturedOutput output) {
        MvcTestResult result = callAs("wrong-key-123456", HttpMethod.GET, "/api/v1/me", null);

        assertThat(result).hasStatus(401);
        assertThat(line(output, "API Key 不正确")).contains("[" + traceId(result) + "]");
        assertThat(line(output, "GET /api/v1/me 401")).contains("用户 -");
        assertThat(output.getAll()).doesNotContain("wrong-key-123456");
    }

    @Test
    void userInputCannotForgeLogLines(CapturedOutput output) {
        createUpstream("a", "a:80");
        assertThat(createSite("a.example.com", "/", "x\\nforged")).hasStatus(422);

        assertThat(line(output, "请求被拒绝,UPSTREAM_NOT_FOUND")).contains("x forged");
    }

    @Test
    void healthCheckIsNotLogged(CapturedOutput output) {
        MvcTestResult result = mvc.get().uri("/healthz").exchange();
        assertThat(result).hasStatusOk().headers().containsHeader(TraceFilter.HEADER);
        assertThat(output.getOut()).doesNotContain("/healthz");
    }

    @Test
    void backgroundCertificateJobHasItsOwnTraceId(CapturedOutput output) {
        createUpstream("a", "a:80");
        String request = traceId(createSite("a.example.com", "/", "a"));

        issuer.runInBackground();
        Awaitility.await().atMost(Duration.ofSeconds(20))
                .until(() -> output.getOut().contains("a.example.com 的证书已签发"));

        Matcher started = Pattern.compile("\\[([0-9a-f]{32})]").matcher(line(output, "开始申请 a.example.com 的证书"));
        assertThat(started.find()).isTrue();
        assertThat(started.group(1)).isNotEqualTo(request);
        assertThat(line(output, "a.example.com 的证书已签发")).contains("[" + started.group(1) + "]");
    }

    private MvcTestResult me(String remoteAddress, String kongRequestId) {
        return mvc.get().uri("/api/v1/me").header("Authorization", "Bearer " + KEY)
                .header("X-Kong-Request-Id", kongRequestId)
                .with(request -> {
                    request.setRemoteAddr(remoteAddress);
                    return request;
                }).exchange();
    }
}
