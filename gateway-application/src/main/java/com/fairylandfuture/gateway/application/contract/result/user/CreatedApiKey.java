package com.fairylandfuture.gateway.application.contract.result.user;

import lombok.AllArgsConstructor;
import lombok.Getter;

import java.time.Instant;

/**
 * 刚创建的密钥。key 是完整的密钥,只在创建时返回这一次。
 */
@Getter
@AllArgsConstructor
public class CreatedApiKey {

    private final long id;
    private final String name;
    private final String key;
    private final Instant expiresAt;
}
