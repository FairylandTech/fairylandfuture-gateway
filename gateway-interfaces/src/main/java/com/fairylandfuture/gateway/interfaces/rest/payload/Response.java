package com.fairylandfuture.gateway.interfaces.rest.payload;

import com.fairylandfuture.gateway.common.enums.ErrorCode;
import com.fairylandfuture.gateway.common.trace.Trace;
import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.net.HttpURLConnection;
import java.util.Map;

/**
 * API 统一的返回格式。code 与 HTTP 状态码相同,出错时 data 为 null,errorCode 说明原因。
 */
@Getter
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public final class Response<T> {

    private final int code;
    private final String message;
    private final T data;
    /**
     * 用来在日志里查找这次请求。
     */
    private final String traceId;
    /**
     * 机器可读的错误码,只在出错时有。
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private final ErrorCode errorCode;
    /**
     * 错误的结构化详情,内容由 errorCode 决定,没有时不返回。
     */
    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    private final Map<String, Object> details;

    public static <T> Response<T> success(T data) {
        return success(HttpURLConnection.HTTP_OK, data);
    }

    /**
     * 用于新建成功,HTTP 状态码应为 201。
     */
    public static <T> Response<T> created(T data) {
        return success(HttpURLConnection.HTTP_CREATED, data);
    }

    public static <T> Response<T> error(int code, ErrorCode errorCode, String message) {
        return error(code, errorCode, message, Map.of());
    }

    public static <T> Response<T> error(int code, ErrorCode errorCode, String message, Map<String, Object> details) {
        return new Response<>(code, message, null, Trace.currentId(), errorCode, details);
    }

    private static <T> Response<T> success(int code, T data) {
        return new Response<>(code, "成功", data, Trace.currentId(), null, null);
    }
}
