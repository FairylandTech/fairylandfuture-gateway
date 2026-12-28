package com.fairylandfuture.gateway.infrastructure.persistence.dataobject.site;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fairylandfuture.gateway.infrastructure.persistence.dataobject.BaseDO;
import lombok.Getter;
import lombok.Setter;

/**
 * 站点访问密钥表。secret 是加密后的完整密钥。
 */
@Getter
@Setter
@TableName("site_keys")
public class SiteKeyDO extends BaseDO {

    @TableField("site_id")
    private Long siteId;
    @TableField("name")
    private String name;
    @TableField("prefix")
    private String prefix;
    @TableField("secret")
    private byte[] secret;
}
