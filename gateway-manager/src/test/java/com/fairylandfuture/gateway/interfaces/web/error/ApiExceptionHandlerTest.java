package com.fairylandfuture.gateway.interfaces.web.error;

import com.fairylandfuture.gateway.common.enums.ErrorCode;
import com.fairylandfuture.gateway.common.exception.DomainException;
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
}
