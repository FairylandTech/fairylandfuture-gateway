package com.fairylandfuture.gateway.interfaces.rest.controller;

import com.fairylandfuture.gateway.interfaces.WebLayerTest;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import java.time.Instant;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 控制器测试共用的检查方法。
 */
abstract class ControllerTest extends WebLayerTest {

    protected static final Instant CREATED = Instant.parse("2026-01-02T03:04:05Z");
    protected static final Instant UPDATED = Instant.parse("2026-02-03T04:05:06Z");

    /**
     * 按原文比较整个响应:字段的名称、顺序、null 是否返回都是接口的一部分,JSON 比较会忽略顺序。
     * data 为了好读可以分行写,比较前去掉换行和缩进。
     */
    protected static void assertData(MvcTestResult result, int status, String data) {
        assertThat(result).hasStatus(status);
        String compact = data.lines().map(String::strip).collect(Collectors.joining());
        assertThat(text(result).replaceFirst("\"traceId\":\"[^\"]*\"}$", "\"traceId\":\"T\"}"))
                .isEqualTo("{\"code\":" + status + ",\"message\":\"成功\",\"data\":" + compact + ",\"traceId\":\"T\"}");
    }

    protected static void assertNoContent(MvcTestResult result) {
        assertThat(result).hasStatus(204);
        assertThat(text(result)).isEmpty();
    }

    /**
     * 请求体没有通过校验,message 里指出是哪个字段。
     */
    protected void assertInvalid(HttpMethod method, String uri, String body, String field) {
        MvcTestResult result = call(method, uri, body);
        assertThat(result).as(body).hasStatus(422);
        assertThat(ControllerTest.<String>read(result, "$.errorCode")).isEqualTo("VALIDATION_FAILED");
        assertThat(ControllerTest.<String>read(result, "$.message")).as(body).contains(field + " ");
    }

    /**
     * 请求无法解析:JSON 格式、字段类型、不认识的字段,或者路径和查询参数的类型不对。
     */
    protected void assertBadRequest(HttpMethod method, String uri, String body) {
        MvcTestResult result = call(method, uri, body);
        assertThat(result).as(uri + " " + body).hasStatus(400);
        assertThat(ControllerTest.<String>read(result, "$.errorCode")).isEqualTo("BAD_REQUEST");
    }
}
