package com.fairylandfuture.gateway.domain.port;

/**
 * 保证同一时间只有一次配置变更。
 */
public interface ChangeLock {

    /**
     * 等待并取得锁,在当前事务结束时自动释放。
     */
    void acquire();
}
