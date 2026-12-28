package com.fairylandfuture.gateway.infrastructure.persistence.repository;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fairylandfuture.gateway.domain.model.audit.AuditLogDomain;
import com.fairylandfuture.gateway.domain.repository.AuditLogRepository;
import com.fairylandfuture.gateway.infrastructure.persistence.dataobject.audit.AuditLogDO;
import com.fairylandfuture.gateway.infrastructure.persistence.mapper.AuditLogMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
@RequiredArgsConstructor
class AuditLogRepositoryImpl implements AuditLogRepository {

    private final AuditLogMapper logs;

    @Override
    public void add(AuditLogDomain log) {
        AuditLogDO row = new AuditLogDO();
        row.setUserName(log.getUserName());
        row.setMethod(log.getMethod());
        row.setPath(log.getPath());
        row.setStatus(log.getStatus());
        row.setDetail(log.getDetail());
        row.setIp(log.getIp());
        logs.insert(row);
    }

    @Override
    public List<AuditLogDomain> findBefore(long before, int limit) {
        return logs.selectList(Wrappers.<AuditLogDO>lambdaQuery()
                        .lt(AuditLogDO::getId, before).orderByDesc(AuditLogDO::getId).last("limit " + limit)).stream()
                .map(row -> AuditLogDomain.builder()
                        .id(row.getId())
                        .userName(row.getUserName())
                        .method(row.getMethod())
                        .path(row.getPath())
                        .status(row.getStatus())
                        .detail(row.getDetail())
                        .ip(row.getIp())
                        .enabled(row.getEnabled())
                        .createdAt(row.getCreatedAt())
                        .updatedAt(row.getUpdatedAt())
                        .build())
                .toList();
    }
}
