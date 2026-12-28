package com.fairylandfuture.gateway.application.contract.result.site;

import com.fairylandfuture.gateway.domain.model.site.SiteKeyDomain;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.time.Instant;

/**
 * 站点访问密钥的信息。prefix 是密钥的开头几位,只用来辨认。
 */
@Getter
@AllArgsConstructor
public class SiteKeyResult {

    private final long id;
    private final String name;
    private final String prefix;
    private final Instant createdAt;

    public static SiteKeyResult of(SiteKeyDomain key) {
        return new SiteKeyResult(key.getId(), key.getName(), key.getPrefix(), key.getCreatedAt());
    }
}
