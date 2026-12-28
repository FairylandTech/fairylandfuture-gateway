package com.fairylandfuture.gateway.domain.model.site.valueobject;

import com.fairylandfuture.gateway.common.support.SecureBytes;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.util.Base64;

/**
 * 完整的访问密钥。只在创建时返回给调用方一次。
 */
@Getter
@AllArgsConstructor
public final class SiteKeySecret {

    /**
     * 固定的开头,与管理 API 的密钥(gwk_)区分。
     */
    private static final String MARK = "gsk_";
    private static final int PREFIX_LENGTH = 10;

    private final String value;

    public static SiteKeySecret generate() {
        return new SiteKeySecret(
                MARK + Base64.getUrlEncoder().withoutPadding().encodeToString(SecureBytes.random(32)));
    }

    /**
     * 开头几位,用来辨认密钥。
     */
    public String prefix() {
        return value.substring(0, PREFIX_LENGTH);
    }

    @Override
    public String toString() {
        return "SiteKeySecret[***]"; // 避免密钥进入日志
    }
}
