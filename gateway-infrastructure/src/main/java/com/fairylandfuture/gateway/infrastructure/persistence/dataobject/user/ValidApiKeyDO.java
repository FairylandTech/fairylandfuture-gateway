package com.fairylandfuture.gateway.infrastructure.persistence.dataobject.user;

import com.fairylandfuture.gateway.common.enums.UserRole;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/**
 * 有效的 API Key 和它所属的用户,关联查询的结果。
 */
@Getter
@Setter
public class ValidApiKeyDO {

    private Long keyId;
    private Instant expiresAt;
    private Long userId;
    private String userName;
    private UserRole role;
}
