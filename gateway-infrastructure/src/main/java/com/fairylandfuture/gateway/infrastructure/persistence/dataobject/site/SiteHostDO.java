package com.fairylandfuture.gateway.infrastructure.persistence.dataobject.site;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fairylandfuture.gateway.infrastructure.persistence.dataobject.BaseDO;
import lombok.Getter;
import lombok.Setter;

/**
 * 站点域名表。
 */
@Getter
@Setter
@TableName("site_domains")
public class SiteHostDO extends BaseDO {

    @TableField("domain")
    private String domain;
    @TableField("site_id")
    private Long siteId;
    @TableField("position")
    private Integer position;
}
