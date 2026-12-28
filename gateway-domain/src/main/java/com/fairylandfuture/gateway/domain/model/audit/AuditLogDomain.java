package com.fairylandfuture.gateway.domain.model.audit;

import lombok.Builder;
import lombok.Getter;

import java.time.Instant;

/**
 * 一条操作日志。id、createdAt 和 updatedAt 在保存之前为 null。
 */
@Getter
@Builder
public class AuditLogDomain {

    private final Long id;
    private final String userName;
    private final String method;
    private final String path;
    private final int status;
    private final String detail;
    private final String ip;
    private final boolean enabled;
    private final Instant createdAt;
    private final Instant updatedAt;
}
