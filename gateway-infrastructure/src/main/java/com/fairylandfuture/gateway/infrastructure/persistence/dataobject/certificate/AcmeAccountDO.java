package com.fairylandfuture.gateway.infrastructure.persistence.dataobject.certificate;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fairylandfuture.gateway.infrastructure.persistence.dataobject.BaseDO;
import lombok.Getter;
import lombok.Setter;

/**
 * ACME 账号表。privateKey 是密文。
 */
@Getter
@Setter
@TableName("acme_accounts")
public class AcmeAccountDO extends BaseDO {

    @TableField("directory")
    private String directory;
    @TableField("account_url")
    private String accountUrl;
    @TableField("private_key")
    private byte[] privateKey;
}
