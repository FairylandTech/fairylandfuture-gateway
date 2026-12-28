package com.fairylandfuture.gateway.application.testkit;

import com.fairylandfuture.gateway.domain.port.ChangeLock;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * 代替数据库的咨询锁。{@link MemoryTransaction} 已经让事务依次执行,这里只记录取锁的次数。
 */
public final class FakeChangeLock implements ChangeLock {

    private final AtomicInteger acquired = new AtomicInteger();

    @Override
    public void acquire() {
        acquired.incrementAndGet();
    }

    public int acquired() {
        return acquired.get();
    }
}
