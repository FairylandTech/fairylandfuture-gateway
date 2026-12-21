package com.fairylandfuture.gateway.application.contract.result.audit;

import com.fairylandfuture.gateway.domain.model.audit.AuditLogDomain;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.time.Instant;

/**
 * 一条操作日志。
 */
@Getter
@AllArgsConstructor
public class AuditLogResult {

    private final long id;
    private final Instant createdAt;
    private final String userName;
    private final String method;
    private final String path;
    private final int status;
    private final String detail;
    private final String ip;

    public static AuditLogResult of(AuditLogDomain log) {
        return new AuditLogResult(log.getId(), log.getCreatedAt(), log.getUserName(), log.getMethod(),
                log.getPath(), log.getStatus(), log.getDetail(), log.getIp());
    }
}
