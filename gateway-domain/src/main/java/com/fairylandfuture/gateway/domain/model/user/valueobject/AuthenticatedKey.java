package com.fairylandfuture.gateway.domain.model.user.valueobject;

import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * 验证通过的密钥和它的使用者。
 */
@Getter
@AllArgsConstructor
public class AuthenticatedKey {

    private final long keyId;
    private final Caller caller;
}
