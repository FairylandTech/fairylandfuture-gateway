package com.fairylandfuture.gateway.infrastructure.persistence.dataobject.upstream;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fairylandfuture.gateway.infrastructure.persistence.dataobject.BaseDO;
import lombok.Getter;
import lombok.Setter;

/**
 * 后端表。
 */
@Getter
@Setter
@TableName("upstreams")
public class UpstreamDO extends BaseDO {

    @TableField("name")
    private String name;
}
