package com.fairylandfuture.gateway.interfaces.web.error;

import com.fairylandfuture.gateway.common.enums.ErrorCode;
import com.fairylandfuture.gateway.common.exception.DomainException;
import com.fairylandfuture.gateway.common.trace.Trace;
import com.fairylandfuture.gateway.interfaces.rest.payload.Response;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ApiExceptionHandlerTest {

    private final ApiExceptionHandler handler = new ApiExceptionHandler();

    @Test
    void unavailableMeansRetryLater() {
        ResponseEntity<Response<Void>> response = handler.handle(DomainException.unavailable(
                ErrorCode.CHANGE_QUEUE_TIMEOUT, "等待其他修改超过 30 秒", Map.of("maxWaitSeconds", 30L)));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(response.getBody()).isNotNull().satisfies(body -> {
            assertThat(body.getCode()).isEqualTo(503);
            assertThat(body.getErrorCode()).isEqualTo(ErrorCode.CHANGE_QUEUE_TIMEOUT);
            assertThat(body.getDetails()).containsEntry("maxWaitSeconds", 30L);
        });
    }

    @Test
    void eachKindOfRejectionHasItsStatus() {
        assertThat(status(DomainException.notFound("不存在"))).isEqualTo(404);
        assertThat(status(DomainException.conflict("冲突"))).isEqualTo(409);
        assertThat(status(DomainException.forbidden("需要管理员权限"))).isEqualTo(403);
        assertThat(status(DomainException.invalid("不合法"))).isEqualTo(422);
        assertThat(status(DomainException.tooLarge(ErrorCode.PACKAGE_TOO_LARGE, "太大", Map.of()))).isEqualTo(413);
        assertThat(status(DomainException.unavailable(ErrorCode.CHANGE_QUEUE_TIMEOUT, "稍后重试", Map.of())))
                .isEqualTo(503);
    }

    /**
     * Spring 和 Tomcat 产生的错误没有自己的错误码。
     */
    @Test
    void errorsWithoutACodeGetOneFromTheStatus() {
        assertThat(ApiExceptionHandler.codeOf(HttpStatus.UNAUTHORIZED)).isEqualTo(ErrorCode.UNAUTHORIZED);
        assertThat(ApiExceptionHandler.codeOf(HttpStatus.FORBIDDEN)).isEqualTo(ErrorCode.FORBIDDEN);
        assertThat(ApiExceptionHandler.codeOf(HttpStatus.NOT_FOUND)).isEqualTo(ErrorCode.NOT_FOUND);
        assertThat(ApiExceptionHandler.codeOf(HttpStatus.METHOD_NOT_ALLOWED)).isEqualTo(ErrorCode.METHOD_NOT_ALLOWED);
        assertThat(ApiExceptionHandler.codeOf(HttpStatus.CONFLICT)).isEqualTo(ErrorCode.CONFLICT);
        assertThat(ApiExceptionHandler.codeOf(HttpStatus.UNSUPPORTED_MEDIA_TYPE))
                .isEqualTo(ErrorCode.UNSUPPORTED_MEDIA_TYPE);
        assertThat(ApiExceptionHandler.codeOf(HttpStatus.UNPROCESSABLE_CONTENT)).isEqualTo(ErrorCode.VALIDATION_FAILED);
        assertThat(ApiExceptionHandler.codeOf(HttpStatus.NOT_ACCEPTABLE)).as("其他 4xx").isEqualTo(ErrorCode.BAD_REQUEST);
        assertThat(ApiExceptionHandler.codeOf(HttpStatus.BAD_GATEWAY)).as("5xx").isEqualTo(ErrorCode.INTERNAL_ERROR);
    }

    @Test
    void internalErrorReturnsTraceId() {
        String id = Trace.newId();
        try (var _ = Trace.start(id)) {
            assertThat(handler.handle(new IllegalStateException("测试")).getBody().getTraceId()).isEqualTo(id);
        }
    }

    private int status(DomainException e) {
        ResponseEntity<Response<Void>> response = handler.handle(e);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().getCode()).as("code 与 HTTP 状态码相同").isEqualTo(response.getStatusCode().value());
        return response.getStatusCode().value();
    }
}
