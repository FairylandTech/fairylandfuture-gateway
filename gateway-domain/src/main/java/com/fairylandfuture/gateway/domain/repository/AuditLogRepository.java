package com.fairylandfuture.gateway.domain.repository;

import com.fairylandfuture.gateway.domain.model.audit.AuditLogDomain;

import java.util.List;

public interface AuditLogRepository {

    void add(AuditLogDomain log);

    /**
     * 编号小于 before 的日志,新的在前。
     */
    List<AuditLogDomain> findBefore(long before, int limit);
}
