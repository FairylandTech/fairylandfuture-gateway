package com.fairylandfuture.gateway.interfaces.web.error;

import com.fairylandfuture.gateway.common.trace.Trace;
import com.fairylandfuture.gateway.interfaces.WebLayerTest;
import com.fairylandfuture.gateway.interfaces.web.trace.TraceFilter;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.RequestDispatcher;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 过滤器里的异常由 Tomcat 转到 /error。这里没有 Tomcat,直接发出转过来之后的请求,只验证这时返回什么。
 * Tomcat 确实会转过来,由 gateway-bootstrap 的 ErrorResponseTest 验证。
 */
class ErrorResponseControllerTest extends WebLayerTest {

    @Test
    void forwardedErrorsUseTheSameFormat() {
        String id = Trace.newId();

        // Tomcat 转发时带上出错的地址和状态码。过滤器看到出错的地址就不再执行,trace id 只留在请求的属性里
        MvcTestResult result = mvc.get().uri("/error").accept(MediaType.TEXT_HTML).with(request -> {
            request.setDispatcherType(DispatcherType.ERROR);
            request.setAttribute(RequestDispatcher.ERROR_REQUEST_URI, "/api/v1/me");
            request.setAttribute(RequestDispatcher.ERROR_STATUS_CODE, 500);
            request.setAttribute(TraceFilter.ATTRIBUTE, id);
            return request;
        }).exchange();

        assertThat(result).hasStatus(500).hasContentTypeCompatibleWith(MediaType.APPLICATION_JSON);
        Map<String, Object> body = read(result, "$");
        assertThat(body).containsOnlyKeys("code", "message", "data", "traceId", "errorCode")
                .containsEntry("errorCode", "INTERNAL_ERROR")
                .containsEntry("code", 500)
                .containsEntry("message", ApiExceptionHandler.INTERNAL_ERROR)
                .containsEntry("data", null)
                .containsEntry("traceId", id);
        assertThat(Trace.currentId()).as("返回后清除").isNull();
    }

    /**
     * /error 不是公开的地址。带着密钥直接访问时没有出错的状态码,按不存在处理。
     */
    @Test
    void directRequestsFindNothing() {
        assertThat(mvc.get().uri("/error")).hasStatus(401);
        assertThat(call(HttpMethod.GET, "/error", null)).hasStatus(404).bodyJson()
                .isLenientlyEqualTo("{\"errorCode\":\"NOT_FOUND\",\"data\":null}");
    }
}
