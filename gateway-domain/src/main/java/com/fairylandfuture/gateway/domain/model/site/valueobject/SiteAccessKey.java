package com.fairylandfuture.gateway.domain.model.site.valueobject;

import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * 下发给代理服务器的访问密钥,带有完整的密钥。
 */
@Getter
@AllArgsConstructor
public final class SiteAccessKey {

    private final long id;
    private final long siteId;
    private final SiteKeySecret secret;
}
