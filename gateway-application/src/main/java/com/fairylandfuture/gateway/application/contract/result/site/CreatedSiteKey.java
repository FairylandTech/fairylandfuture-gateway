package com.fairylandfuture.gateway.application.contract.result.site;

import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * 刚创建的站点访问密钥。key 是完整的密钥,只在创建时返回这一次。
 */
@Getter
@AllArgsConstructor
public class CreatedSiteKey {

    private final long id;
    private final String name;
    private final String key;
}
