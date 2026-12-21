package com.fairylandfuture.gateway.interfaces.rest.payload.audit;

import com.fairylandfuture.gateway.application.contract.result.audit.AuditLogResult;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.time.Instant;

/**
 * 一条操作日志。
 */
@Getter
@AllArgsConstructor
public class AuditLogResponse {

    @Schema(description = "编号,翻页时传给 before")
    private final long id;
    @Schema(description = "操作时间")
    private final Instant createdAt;
    @Schema(description = "操作人的用户名")
    private final String user;
    @Schema(description = "HTTP 方法")
    private final String method;
    @Schema(description = "请求路径")
    private final String path;
    @Schema(description = "HTTP 状态码")
    private final int status;
    @Schema(description = "操作说明,没有时为 null")
    private final String detail;
    @Schema(description = "来源 IP")
    private final String ip;

    public static AuditLogResponse of(AuditLogResult log) {
        return new AuditLogResponse(log.getId(), log.getCreatedAt(), log.getUserName(), log.getMethod(),
                log.getPath(), log.getStatus(), log.getDetail(), log.getIp());
    }
}
