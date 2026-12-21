package com.fairylandfuture.gateway.common.enums;

/**
 * 证书的状态。PENDING 等待签发,ACTIVE 可用,FAILED 签发失败,EXPIRED 已过期。
 */
public enum CertificateState {
    PENDING, ACTIVE, FAILED, EXPIRED
}
