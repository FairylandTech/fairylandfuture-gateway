package com.fairylandfuture.gateway.infrastructure.persistence.dataobject.audit;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fairylandfuture.gateway.infrastructure.persistence.dataobject.BaseDO;
import lombok.Getter;
import lombok.Setter;

/**
 * 操作日志表。
 */
@Getter
@Setter
@TableName("audit_logs")
public class AuditLogDO extends BaseDO {

    @TableField("user_name")
    private String userName;
    @TableField("method")
    private String method;
    @TableField("path")
    private String path;
    @TableField("status")
    private Integer status;
    @TableField("detail")
    private String detail;
    @TableField("ip")
    private String ip;
}
