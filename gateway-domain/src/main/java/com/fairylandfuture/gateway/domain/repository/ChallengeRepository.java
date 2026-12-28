package com.fairylandfuture.gateway.domain.repository;

import java.util.Optional;

/**
 * 证书机构验证域名时读取的应答内容。
 */
public interface ChallengeRepository {

    Optional<String> findKeyAuthorization(String token);

    void save(String token, String keyAuthorization);

    void remove(String token);
}
