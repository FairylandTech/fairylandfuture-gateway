package com.fairylandfuture.gateway.infrastructure.persistence.dataobject.user;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fairylandfuture.gateway.common.enums.UserRole;
import com.fairylandfuture.gateway.infrastructure.persistence.dataobject.BaseDO;
import lombok.Getter;
import lombok.Setter;

/**
 * 用户表。
 */
@Getter
@Setter
@TableName("users")
public class UserDO extends BaseDO {

    @TableField("name")
    private String name;
    @TableField("role")
    private UserRole role;
}
