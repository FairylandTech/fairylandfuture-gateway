package com.fairylandfuture.gateway.interfaces.rest.payload.site;

import com.fairylandfuture.gateway.application.contract.shared.RateLimitSetting;
import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Positive;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * 每秒、每分钟、每小时最多的请求数,至少设置一个。请求和响应共用。
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@JsonInclude(JsonInclude.Include.NON_NULL)
public class RateLimitPayload {

    @Positive
    @Schema(description = "每秒最多的请求数", example = "10")
    private Integer second;
    @Positive
    @Schema(description = "每分钟最多的请求数,不能小于 second", example = "300")
    private Integer minute;
    @Positive
    @Schema(description = "每小时最多的请求数,不能小于 second 和 minute", example = "10000")
    private Integer hour;

    static RateLimitPayload of(RateLimitSetting limit) {
        return limit == null ? null : new RateLimitPayload(limit.getSecond(), limit.getMinute(), limit.getHour());
    }

    RateLimitSetting toSetting() {
        return new RateLimitSetting(second, minute, hour);
    }
}
