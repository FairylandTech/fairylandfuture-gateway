package com.fairylandfuture.gateway;

import com.fairylandfuture.gateway.application.service.AuthenticationServiceApplication;
import com.fairylandfuture.gateway.interfaces.web.trace.TraceFilter;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * 过滤器抛出异常时的返回格式。MockMvc 不会转到 /error,需要启动真实的 Tomcat。
 * 转到 /error 之后返回什么,由 gateway-interfaces 的 ErrorResponseControllerTest 验证。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ErrorResponseTest extends IntegrationTest {

    @LocalServerPort
    private int port;
    @MockitoBean
    private AuthenticationServiceApplication authentication;

    @Test
    void filterErrorsUseTheSameFormat() throws Exception {
        when(authentication.authenticate(any())).thenThrow(new IllegalStateException("数据库不可用"));

        HttpResponse<String> response;
        try (HttpClient http = HttpClient.newHttpClient()) {
            response = http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/me"))
                            .header("Authorization", "Bearer x").header("Accept", "text/html").build(),
                    HttpResponse.BodyHandlers.ofString());
        }

        assertThat(response.statusCode()).isEqualTo(500);
        Map<String, Object> body = JsonPath.read(response.body(), "$");
        assertThat(body).containsOnlyKeys("code", "message", "data", "traceId", "errorCode")
                .containsEntry("errorCode", "INTERNAL_ERROR")
                .containsEntry("code", 500)
                .containsEntry("data", null)
                .containsEntry("traceId", response.headers().firstValue(TraceFilter.HEADER).orElseThrow());
        assertThat((String) body.get("message")).as("不返回异常的内容").isNotBlank().doesNotContain("数据库不可用");
    }
}
