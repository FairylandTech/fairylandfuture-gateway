package com.fairylandfuture.gateway.infrastructure.persistence.dataobject.user;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fairylandfuture.gateway.infrastructure.persistence.dataobject.BaseDO;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/**
 * API Key 表。
 */
@Getter
@Setter
@TableName("api_keys")
public class ApiKeyDO extends BaseDO {

    @TableField("user_id")
    private Long userId;
    @TableField("name")
    private String name;
    @TableField("prefix")
    private String prefix;
    @TableField("hash")
    private byte[] hash;
    @TableField("expires_at")
    private Instant expiresAt;
    @TableField("last_used_at")
    private Instant lastUsedAt;
}
