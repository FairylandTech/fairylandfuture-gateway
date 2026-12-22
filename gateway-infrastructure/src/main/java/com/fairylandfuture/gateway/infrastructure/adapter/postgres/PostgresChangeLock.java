package com.fairylandfuture.gateway.infrastructure.adapter.postgres;

import com.fairylandfuture.gateway.domain.port.ChangeLock;
import com.fairylandfuture.gateway.infrastructure.persistence.mapper.LockMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
class PostgresChangeLock implements ChangeLock {

    private static final long LOCK_KEY = 0x6B6F6E67; // "kong"

    private final LockMapper locks;

    @Override
    public void acquire() {
        locks.acquire(LOCK_KEY);
    }
}
