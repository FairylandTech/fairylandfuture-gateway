package com.fairylandfuture.gateway.application.contract.command;

import com.fairylandfuture.gateway.domain.model.audit.AuditLogDomain;
import lombok.Builder;
import lombok.Getter;

/**
 * 要记入操作日志的一次请求。
 */
@Getter
@Builder
public class AuditCommand {

    private final String userName;
    private final String method;
    private final String path;
    private final int status;
    private final String detail;
    private final String ip;

    public AuditLogDomain toDomain() {
        return AuditLogDomain.builder().userName(userName).method(method).path(path).status(status)
                .detail(detail).ip(ip).enabled(true).build();
    }
}
