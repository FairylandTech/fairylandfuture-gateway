package com.fairylandfuture.gateway.domain.model.user.valueobject;

import com.fairylandfuture.gateway.common.support.Hashes;
import com.fairylandfuture.gateway.common.support.SecureBytes;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.util.Base64;

/**
 * 完整的密钥。只在创建时返回给调用方一次,数据库里只保存哈希。
 */
@Getter
@AllArgsConstructor
public final class ApiKeySecret {

    /**
     * 固定的开头,便于在日志或代码仓库里发现泄露的密钥。
     */
    private static final String MARK = "gwk_";
    private static final int PREFIX_LENGTH = 10;

    private final String value;

    public static ApiKeySecret generate() {
        return new ApiKeySecret(
                MARK + Base64.getUrlEncoder().withoutPadding().encodeToString(SecureBytes.random(32)));
    }

    /**
     * 开头几位,用来辨认密钥。
     */
    public String prefix() {
        return value.substring(0, PREFIX_LENGTH);
    }

    /**
     * 密钥是 256 位随机数,无法穷举,不需要加盐或慢哈希。
     */
    public byte[] hash() {
        return Hashes.sha256(value);
    }

    @Override
    public String toString() {
        return "ApiKeySecret[***]"; // 避免密钥进入日志
    }
}
