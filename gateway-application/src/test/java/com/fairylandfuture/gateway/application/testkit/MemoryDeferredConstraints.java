package com.fairylandfuture.gateway.application.testkit;

import com.fairylandfuture.gateway.domain.port.DeferredConstraints;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * 检查 site_rules 上提交时才检查的两个唯一约束:同一站点的顺序和路径都不能重复。
 * 违反时抛出 DuplicateKeyException,它是 DataIntegrityViolationException 的子类。
 */
public final class MemoryDeferredConstraints implements DeferredConstraints {

    private final MemoryDatabase database;
    private final AtomicInteger checks = new AtomicInteger();

    MemoryDeferredConstraints(MemoryDatabase database) {
        this.database = database;
    }

    @Override
    public void check() {
        checks.incrementAndGet();
        database.checkDeferredConstraints();
    }

    public int checks() {
        return checks.get();
    }
}
