package com.fairylandfuture.gateway.domain.repository;

import com.fairylandfuture.gateway.domain.model.certificate.AcmeAccountDomain;

import java.util.Optional;

/**
 * 私钥由实现加密后保存。
 */
public interface AcmeAccountRepository {

    Optional<AcmeAccountDomain> find(String directory);

    void add(AcmeAccountDomain account);

    void remove(String directory);
}
