package com.fairylandfuture.gateway.infrastructure.persistence.dataobject.certificate;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fairylandfuture.gateway.infrastructure.persistence.dataobject.BaseDO;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/**
 * 证书表。privateKey 是密文。
 */
@Getter
@Setter
@TableName("certificates")
public class CertificateDO extends BaseDO {

    @TableField("domain")
    private String domain;
    @TableField("site_domain")
    private String siteDomain;
    @TableField("directory")
    private String directory;
    @TableField("chain")
    private String chain;
    @TableField("private_key")
    private byte[] privateKey;
    @TableField("expires_at")
    private Instant expiresAt;
    @TableField("failures")
    private Integer failures;
    @TableField("last_error")
    private String lastError;
    @TableField("last_attempt_at")
    private Instant lastAttemptAt;
    @TableField("next_attempt_at")
    private Instant nextAttemptAt;
    @TableField("renewal_checked_at")
    private Instant renewalCheckedAt;
    @TableField("waiting_dns")
    private Boolean waitingDns;
    @TableField("unconfirmed")
    private Boolean unconfirmed;
    @TableField("previous_directory")
    private String previousDirectory;
    @TableField("previous_chain")
    private String previousChain;
    /**
     * 密文,与 privateKey 用同一个域名加密。
     */
    @TableField("previous_private_key")
    private byte[] previousPrivateKey;
    @TableField("previous_expires_at")
    private Instant previousExpiresAt;
}
