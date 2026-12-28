package com.fairylandfuture.gateway.infrastructure.persistence.repository;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fairylandfuture.gateway.domain.model.certificate.AcmeAccountDomain;
import com.fairylandfuture.gateway.domain.repository.AcmeAccountRepository;
import com.fairylandfuture.gateway.infrastructure.persistence.dataobject.certificate.AcmeAccountDO;
import com.fairylandfuture.gateway.infrastructure.persistence.mapper.AcmeAccountMapper;
import com.fairylandfuture.gateway.infrastructure.shared.SecretCipher;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
@RequiredArgsConstructor
class AcmeAccountRepositoryImpl implements AcmeAccountRepository {

    private final AcmeAccountMapper accounts;
    private final SecretCipher cipher;

    @Override
    public Optional<AcmeAccountDomain> find(String directory) {
        return Optional.ofNullable(accounts.selectOne(Wrappers.<AcmeAccountDO>lambdaQuery()
                        .eq(AcmeAccountDO::getDirectory, directory)))
                .map(row -> AcmeAccountDomain.builder()
                        .id(row.getId())
                        .directory(row.getDirectory())
                        .accountUrl(row.getAccountUrl())
                        .privateKey(cipher.decrypt(directory, row.getPrivateKey()))
                        .enabled(row.getEnabled())
                        .createdAt(row.getCreatedAt())
                        .updatedAt(row.getUpdatedAt())
                        .build());
    }

    @Override
    public void add(AcmeAccountDomain account) {
        AcmeAccountDO row = new AcmeAccountDO();
        row.setDirectory(account.getDirectory());
        row.setAccountUrl(account.getAccountUrl());
        row.setPrivateKey(cipher.encrypt(account.getDirectory(), account.getPrivateKey()));
        accounts.insert(row);
    }

    @Override
    public void remove(String directory) {
        accounts.delete(Wrappers.<AcmeAccountDO>lambdaQuery().eq(AcmeAccountDO::getDirectory, directory));
    }
}
