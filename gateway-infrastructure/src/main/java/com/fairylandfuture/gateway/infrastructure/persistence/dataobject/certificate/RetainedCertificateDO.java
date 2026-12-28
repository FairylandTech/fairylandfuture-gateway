package com.fairylandfuture.gateway.infrastructure.persistence.dataobject.certificate;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fairylandfuture.gateway.infrastructure.persistence.dataobject.BaseDO;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/**
 * 已移除的域名的证书表,(owner_id, domain) 不重复。privateKey 是密文,与证书表的相同。
 */
@Getter
@Setter
@TableName("retained_certificates")
public class RetainedCertificateDO extends BaseDO {

    @TableField("domain")
    private String domain;
    @TableField("owner_id")
    private Long ownerId;
    @TableField("directory")
    private String directory;
    @TableField("chain")
    private String chain;
    @TableField("private_key")
    private byte[] privateKey;
    @TableField("expires_at")
    private Instant expiresAt;
    @TableField("next_attempt_at")
    private Instant nextAttemptAt;
    @TableField("renewal_checked_at")
    private Instant renewalCheckedAt;
    @TableField("removed_at")
    private Instant removedAt;
}
