package com.fairylandfuture.gateway.infrastructure.persistence.migration;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fairylandfuture.gateway.infrastructure.persistence.dataobject.migration.GatewayMigrationDO;
import com.fairylandfuture.gateway.infrastructure.persistence.mapper.GatewayMigrationMapper;
import com.fairylandfuture.gateway.infrastructure.persistence.mapper.LegacyProtectionMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 0.2.x 的访问控制不会转换为插件设置,也不再读取。照常启动的话,原来需要密钥、限制 IP 的网站会悄悄变成公开访问,
 * 所以发现还有这样的设置时停止启动,Kong 继续使用原来的配置。没有设置过访问控制的数据库不受影响。
 */
@Component
@RequiredArgsConstructor
class LegacyProtectionGuard {

    /**
     * 0.3.0 开发期间的版本转换过,完成后记为步骤 2。这个编号不能用于其他步骤。
     */
    static final int CONVERTED = 2;

    private final LegacyProtectionMapper legacy;
    private final GatewayMigrationMapper records;

    void check() {
        if (legacy.hasTable() && legacy.hasAny() && !records.exists(Wrappers.<GatewayMigrationDO>lambdaQuery()
                .eq(GatewayMigrationDO::getVersion, CONVERTED))) {
            throw new IllegalStateException("""
                    数据库里有 0.2.x 的访问控制(IP 黑白名单、访问密钥或限流),这个版本不支持转换,manager 停止启动,\
                    Kong 继续使用原来的配置。请换回 0.2.x,处理方法见 docs/operations.md 的“升级到 0.3.0”""");
        }
    }
}
