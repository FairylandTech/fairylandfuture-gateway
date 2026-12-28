package com.fairylandfuture.gateway.domain.repository;

import com.fairylandfuture.gateway.domain.model.user.ApiKeyDomain;
import com.fairylandfuture.gateway.domain.model.user.valueobject.ApiKeySecret;
import com.fairylandfuture.gateway.domain.model.user.valueobject.AuthenticatedKey;

import java.util.List;
import java.util.Optional;

public interface ApiKeyRepository {

    List<ApiKeyDomain> findAll(long userId);

    /**
     * 只返回没有过期、且用户没有停用的密钥。
     */
    Optional<AuthenticatedKey> findValid(ApiKeySecret secret);

    /**
     * 返回新密钥的编号。
     */
    long add(ApiKeyDomain key, ApiKeySecret secret);

    /**
     * 更新最后使用时间。
     */
    void touch(long keyId);

    /**
     * ownerId 为 null 时不限制所属用户。没有找到时返回 false。
     */
    boolean remove(long keyId, Long ownerId);
}
