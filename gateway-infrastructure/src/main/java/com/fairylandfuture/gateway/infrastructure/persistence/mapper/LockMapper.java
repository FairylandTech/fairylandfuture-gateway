package com.fairylandfuture.gateway.infrastructure.persistence.mapper;

import org.apache.ibatis.annotations.Select;

public interface LockMapper {

    /**
     * 等待并取得 Postgres 的咨询锁,事务结束时自动释放。
     */
    @Select("select true from pg_advisory_xact_lock(#{key})")
    boolean acquire(long key);
}
