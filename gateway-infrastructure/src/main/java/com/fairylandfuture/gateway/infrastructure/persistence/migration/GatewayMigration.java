package com.fairylandfuture.gateway.infrastructure.persistence.migration;

/**
 * manager 启动时执行一次的迁移步骤,用于 schema.sql 不适合做的事:每次启动都执行会锁表的约束修改、数据转换。
 * 每个步骤在自己的事务里执行,完成后记入 gateway_migrations,以后不再执行。
 * 以后的版本不能修改已发布的步骤,只能添加新的。
 */
interface GatewayMigration {

    /**
     * 步骤的编号,不能重复,按从小到大的顺序执行。
     */
    int version();

    String description();

    /**
     * 执行迁移。失败时抛出异常,本步骤的修改全部回滚,manager 停止启动。
     * 可能遇到已经部分符合的数据库,例如从备份恢复的,所以要先检查,只修改不符合的部分。
     */
    void apply();
}
