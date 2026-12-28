package com.fairylandfuture.gateway.domain.model.user.valueobject;

import java.security.MessageDigest;

/**
 * 内置管理员的密钥,由 .env 的 GATEWAY_ADMIN_KEY 指定,不保存在数据库里。
 */
public final class BuiltInKey {

    private final byte[] hash;

    public BuiltInKey(String value) {
        this.hash = new ApiKeySecret(value).hash();
    }

    /**
     * 固定时间比较,避免通过响应时间猜出密钥。
     */
    public boolean matches(ApiKeySecret secret) {
        return MessageDigest.isEqual(secret.hash(), hash);
    }
}
