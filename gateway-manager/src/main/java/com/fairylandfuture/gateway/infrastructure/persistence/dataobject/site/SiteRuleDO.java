package com.fairylandfuture.gateway.infrastructure.persistence.dataobject.site;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fairylandfuture.gateway.common.enums.SiteRuleType;
import com.fairylandfuture.gateway.infrastructure.persistence.dataobject.BaseDO;
import lombok.Getter;
import lombok.Setter;

/**
 * 站点规则表,(site_id, position) 和 (site_id, path) 不重复,两项都在提交时才检查。upstreamName 来自关联查询。
 */
@Getter
@Setter
@TableName("site_rules")
public class SiteRuleDO extends BaseDO {

    @TableField("site_id")
    private Long siteId;
    @TableField("position")
    private Integer position;
    @TableField("path")
    private String path;
    @TableField("type")
    private SiteRuleType type;
    @TableField("upstream_id")
    private Long upstreamId;
    @TableField(exist = false)
    private String upstreamName;
    @TableField("websocket")
    private Boolean websocket;
    @TableField("spa_fallback")
    private Boolean spaFallback;
    @TableField("require_key")
    private Boolean requireKey;
    @TableField("limit_second")
    private Integer limitSecond;
    @TableField("limit_minute")
    private Integer limitMinute;
    @TableField("limit_hour")
    private Integer limitHour;
    @TableField("read_timeout")
    private Integer readTimeout;
    @TableField("strip_prefix")
    private Boolean stripPrefix;
}
