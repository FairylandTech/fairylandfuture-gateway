package com.fairylandfuture.gateway.infrastructure.persistence.dataobject;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/**
 * 每个表都有的字段。新增时都不用赋值,由数据库生成。
 */
@Getter
@Setter
public abstract class BaseDO {

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;
    /**
     * 是否启用,不表示删除。目前只有用户表生效,其他表预留。
     */
    @TableField("enabled")
    private Boolean enabled;
    @TableField("created_at")
    private Instant createdAt;
    /**
     * 不用赋值,updateById 时由数据库更新。手写的 update 语句要自己更新。
     */
    @TableField(value = "updated_at", update = "now()", updateStrategy = FieldStrategy.ALWAYS)
    private Instant updatedAt;
}
