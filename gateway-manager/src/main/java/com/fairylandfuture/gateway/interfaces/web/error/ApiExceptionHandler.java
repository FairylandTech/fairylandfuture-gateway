package com.fairylandfuture.gateway.interfaces.web.error;

import com.fairylandfuture.gateway.common.enums.ErrorCode;
import com.fairylandfuture.gateway.common.exception.DomainException;
import com.fairylandfuture.gateway.common.exception.ProxyRejectedException;
import com.fairylandfuture.gateway.common.exception.ProxyUnavailableException;
import com.fairylandfuture.gateway.interfaces.rest.payload.Response;
import com.fairylandfuture.gateway.interfaces.web.shared.LogText;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.*;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

import java.util.Map;
import java.util.stream.Collectors;

@Slf4j
@RestControllerAdvice
class ApiExceptionHandler extends ResponseEntityExceptionHandler {

    static final String INTERNAL_ERROR = "内部错误,详情见 manager 日志";

    static ResponseEntity<Response<Void>> error(HttpStatus status, ErrorCode code, String message,
                                                Map<String, Object> details) {
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON)
                .body(Response.error(status.value(), code, message, details));
    }

    /**
     * 由 Spring 或 Tomcat 产生的错误没有自己的错误码,按状态码确定。
     */
    static ErrorCode codeOf(HttpStatusCode status) {
        return switch (status.value()) {
            case 401 -> ErrorCode.UNAUTHORIZED;
            case 403 -> ErrorCode.FORBIDDEN;
            case 404 -> ErrorCode.NOT_FOUND;
            case 405 -> ErrorCode.METHOD_NOT_ALLOWED;
            case 409 -> ErrorCode.CONFLICT;
            case 415 -> ErrorCode.UNSUPPORTED_MEDIA_TYPE;
            case 422 -> ErrorCode.VALIDATION_FAILED;
            default -> status.is4xxClientError() ? ErrorCode.BAD_REQUEST : ErrorCode.INTERNAL_ERROR;
        };
    }

    @ExceptionHandler
    ResponseEntity<Response<Void>> handle(DomainException e) {
        HttpStatus status = switch (e.getType()) {
            case NOT_FOUND -> HttpStatus.NOT_FOUND;
            case CONFLICT -> HttpStatus.CONFLICT;
            case FORBIDDEN -> HttpStatus.FORBIDDEN;
            case INVALID -> HttpStatus.UNPROCESSABLE_CONTENT;
            case TOO_LARGE -> HttpStatus.CONTENT_TOO_LARGE;
            case UNAVAILABLE -> HttpStatus.SERVICE_UNAVAILABLE;
        };
        log.info("请求被拒绝,{}:{}", e.getCode(), LogText.singleLine(e.getMessage()));
        return error(status, e.getCode(), e.getMessage(), e.getDetails());
    }

    @ExceptionHandler
    ResponseEntity<Response<Void>> handle(ProxyRejectedException e) {
        log.warn("Kong 拒绝了配置,修改已回滚:{}", LogText.singleLine(e.getMessage()));
        return error(HttpStatus.UNPROCESSABLE_CONTENT, ErrorCode.KONG_REJECTED,
                "Kong 校验未通过,修改已回滚:" + e.getMessage(), Map.of());
    }

    @ExceptionHandler
    ResponseEntity<Response<Void>> handle(ProxyUnavailableException e) {
        log.error("Kong 未响应,修改已回滚:{}", e.getMessage() + (e.getCause() == null ? "" : "," + e.getCause()));
        return error(HttpStatus.SERVICE_UNAVAILABLE, ErrorCode.KONG_UNAVAILABLE, "Kong 未响应,修改已回滚", Map.of());
    }

    @ExceptionHandler
    ResponseEntity<Response<Void>> handle(Exception e) {
        log.error("未预期的错误", e);
        return error(HttpStatus.INTERNAL_SERVER_ERROR, ErrorCode.INTERNAL_ERROR, INTERNAL_ERROR, Map.of());
    }

    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(
            MethodArgumentNotValidException e, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        String detail = e.getBindingResult().getFieldErrors().stream()
                .map(error -> error.getField() + " " + error.getDefaultMessage())
                .sorted()
                .collect(Collectors.joining(";"));
        log.info("请求内容不合法:{}", detail);
        HttpStatus unprocessable = HttpStatus.UNPROCESSABLE_CONTENT;
        return handleExceptionInternal(
                e, ProblemDetail.forStatusAndDetail(unprocessable, detail), headers, unprocessable, request);
    }

    /**
     * Spring 自己的错误(例如 JSON 格式错误、方法不支持)都以 ProblemDetail 传到这里。
     */
    @Override
    protected ResponseEntity<Object> createResponseEntity(
            Object body, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        String message = body instanceof ProblemDetail problem && problem.getDetail() != null
                ? problem.getDetail() : HttpStatus.valueOf(status.value()).getReasonPhrase();
        return ResponseEntity.status(status).headers(headers).contentType(MediaType.APPLICATION_JSON)
                .body(Response.error(status.value(), codeOf(status), message));
    }
}
