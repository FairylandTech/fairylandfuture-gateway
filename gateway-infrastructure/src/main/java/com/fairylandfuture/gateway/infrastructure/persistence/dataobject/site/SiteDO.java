package com.fairylandfuture.gateway.infrastructure.persistence.dataobject.site;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fairylandfuture.gateway.infrastructure.persistence.dataobject.BaseDO;
import lombok.Getter;
import lombok.Setter;

/**
 * 站点表。ownerName 来自关联查询。
 */
@Getter
@Setter
@TableName("sites")
public class SiteDO extends BaseDO {

    @TableField("name")
    private String name;
    @TableField("owner_id")
    private Long ownerId;
    @TableField(exist = false)
    private String ownerName;
    @TableField("force_https")
    private Boolean forceHttps;
    @TableField("current_release")
    private Integer currentRelease;
    @TableField("external_ref")
    private String externalRef;
}
