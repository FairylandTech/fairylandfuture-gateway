package com.fairylandfuture.gateway.infrastructure.persistence.migration;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fairylandfuture.gateway.common.support.Elapsed;
import com.fairylandfuture.gateway.domain.port.ChangeLock;
import com.fairylandfuture.gateway.infrastructure.persistence.dataobject.migration.GatewayMigrationDO;
import com.fairylandfuture.gateway.infrastructure.persistence.mapper.GatewayMigrationMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Comparator;
import java.util.List;

/**
 * 启动时先确认数据库可以由这个版本使用,再按顺序执行还没有完成的迁移步骤,最后执行每次启动都要做的检查。
 * <p>
 * 在全部单例创建之后执行:此时 schema.sql 已经执行完,而管理 API 还没有开始监听,定时任务也还没有开始。
 * 所以迁移完成之前,不会有修改或定时校准向 Kong 下发配置。任何一步失败都会停止启动,Kong 继续使用原来的配置。
 */
@Slf4j
@Component
@RequiredArgsConstructor
class MigrationRunner implements SmartInitializingSingleton {

    private final List<GatewayMigration> migrations;
    private final List<StartupCheck> checks;
    private final LegacyProtectionGuard legacyProtection;
    private final GatewayMigrationMapper records;
    private final ChangeLock lock;
    private final TransactionTemplate transaction;

    @Override
    public void afterSingletonsInstantiated() {
        run();
    }

    void run() {
        legacyProtection.check();
        List<GatewayMigration> ordered = migrations.stream()
                .sorted(Comparator.comparingInt(GatewayMigration::version)).toList();
        for (int i = 1; i < ordered.size(); i++) {
            if (ordered.get(i).version() == ordered.get(i - 1).version()) {
                throw new IllegalStateException("迁移步骤的编号重复:" + ordered.get(i).version());
            }
        }
        ordered.forEach(this::apply);
        checks.forEach(StartupCheck::check);
    }

    /**
     * 步骤的修改和完成记录在同一个事务里提交。取得与配置下发相同的锁,不与其他修改同时进行。
     */
    private void apply(GatewayMigration migration) {
        transaction.executeWithoutResult(status -> {
            lock.acquire();
            if (records.exists(Wrappers.<GatewayMigrationDO>lambdaQuery()
                    .eq(GatewayMigrationDO::getVersion, migration.version()))) {
                return;
            }
            long start = System.nanoTime();
            try {
                migration.apply();
            } catch (RuntimeException e) {
                throw new IllegalStateException(
                        "迁移步骤 " + migration.version() + "(" + migration.description() + ")失败,已回滚", e);
            }
            GatewayMigrationDO record = new GatewayMigrationDO();
            record.setVersion(migration.version());
            record.setDescription(migration.description());
            records.insert(record);
            log.info("迁移步骤 {} 已完成:{},用时 {} ms", migration.version(), migration.description(),
                    Elapsed.millisSince(start));
        });
    }
}
