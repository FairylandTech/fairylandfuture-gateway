package com.fairylandfuture.gateway.infrastructure.persistence.dataobject.upstream;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fairylandfuture.gateway.infrastructure.persistence.dataobject.BaseDO;
import lombok.Getter;
import lombok.Setter;

/**
 * 后端地址表,(upstream_id, position) 不重复。
 */
@Getter
@Setter
@TableName("upstream_targets")
public class UpstreamTargetDO extends BaseDO {

    @TableField("upstream_id")
    private Long upstreamId;
    @TableField("position")
    private Integer position;
    @TableField("host")
    private String host;
    @TableField("port")
    private Integer port;
}
