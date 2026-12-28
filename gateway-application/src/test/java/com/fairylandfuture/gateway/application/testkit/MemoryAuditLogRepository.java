package com.fairylandfuture.gateway.application.testkit;

import com.fairylandfuture.gateway.application.testkit.Rows.AuditLogRow;
import com.fairylandfuture.gateway.domain.model.audit.AuditLogDomain;
import com.fairylandfuture.gateway.domain.repository.AuditLogRepository;

import java.util.Comparator;
import java.util.List;

final class MemoryAuditLogRepository implements AuditLogRepository {

    private final MemoryDatabase database;

    MemoryAuditLogRepository(MemoryDatabase database) {
        this.database = database;
    }

    @Override
    public void add(AuditLogDomain log) {
        AuditLogRow row = new AuditLogRow();
        row.userName = log.getUserName();
        row.method = log.getMethod();
        row.path = log.getPath();
        row.status = log.getStatus();
        row.detail = log.getDetail();
        row.ip = log.getIp();
        database.auditLogs.insert(row);
    }

    @Override
    public List<AuditLogDomain> findBefore(long before, int limit) {
        return database.auditLogs.stream().filter(row -> row.id < before)
                .sorted(Comparator.comparingLong((AuditLogRow row) -> row.id).reversed()).limit(limit)
                .map(row -> AuditLogDomain.builder().id(row.id).userName(row.userName).method(row.method)
                        .path(row.path).status(row.status).detail(row.detail).ip(row.ip).enabled(row.enabled)
                        .createdAt(row.createdAt).updatedAt(row.updatedAt).build())
                .toList();
    }
}
