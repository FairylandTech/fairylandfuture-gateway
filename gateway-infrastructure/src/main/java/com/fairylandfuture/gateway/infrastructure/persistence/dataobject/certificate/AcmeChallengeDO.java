package com.fairylandfuture.gateway.infrastructure.persistence.dataobject.certificate;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fairylandfuture.gateway.infrastructure.persistence.dataobject.BaseDO;
import lombok.Getter;
import lombok.Setter;

/**
 * 域名验证应答表。
 */
@Getter
@Setter
@TableName("acme_challenges")
public class AcmeChallengeDO extends BaseDO {

    @TableField("token")
    private String token;
    @TableField("key_authorization")
    private String keyAuthorization;
}
