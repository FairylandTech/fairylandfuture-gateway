package com.fairylandfuture.gateway.infrastructure.persistence.dataobject.migration;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fairylandfuture.gateway.infrastructure.persistence.dataobject.BaseDO;
import lombok.Getter;
import lombok.Setter;

/**
 * 已完成的启动迁移,version 不重复。
 */
@Getter
@Setter
@TableName("gateway_migrations")
public class GatewayMigrationDO extends BaseDO {

    @TableField("version")
    private Integer version;
    @TableField("description")
    private String description;
}
