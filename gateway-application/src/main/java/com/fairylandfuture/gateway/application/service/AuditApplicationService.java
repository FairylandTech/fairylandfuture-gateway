package com.fairylandfuture.gateway.application.service;

import com.fairylandfuture.gateway.application.contract.command.AuditCommand;
import com.fairylandfuture.gateway.application.contract.result.audit.AuditLogResult;
import com.fairylandfuture.gateway.domain.repository.AuditLogRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;

@Slf4j
@Service
@RequiredArgsConstructor
public class AuditApplicationService {

    private static final int MAX_PAGE_SIZE = 500;

    private final AuditLogRepository logs;

    /**
     * 操作此时已经完成,记录失败时只写日志,不影响返回结果。
     */
    public void record(AuditCommand entry) {
        try {
            logs.add(entry.toDomain());
        } catch (RuntimeException e) {
            log.error("操作日志写入失败:{} {} {}", entry.getUserName(), entry.getMethod(), entry.getPath(), e);
        }
    }

    public List<AuditLogResult> findBefore(long before, int limit) {
        return logs.findBefore(before, Math.clamp(limit, 1, MAX_PAGE_SIZE)).stream()
                .map(AuditLogResult::of).toList();
    }
}
