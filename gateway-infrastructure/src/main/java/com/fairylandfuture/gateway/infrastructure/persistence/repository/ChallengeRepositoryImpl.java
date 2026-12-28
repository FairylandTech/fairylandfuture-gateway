package com.fairylandfuture.gateway.infrastructure.persistence.repository;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fairylandfuture.gateway.domain.repository.ChallengeRepository;
import com.fairylandfuture.gateway.infrastructure.persistence.dataobject.certificate.AcmeChallengeDO;
import com.fairylandfuture.gateway.infrastructure.persistence.mapper.AcmeChallengeMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
@RequiredArgsConstructor
class ChallengeRepositoryImpl implements ChallengeRepository {

    private final AcmeChallengeMapper challenges;

    @Override
    public Optional<String> findKeyAuthorization(String token) {
        return Optional.ofNullable(challenges.selectOne(Wrappers.<AcmeChallengeDO>lambdaQuery()
                        .eq(AcmeChallengeDO::getToken, token)))
                .map(AcmeChallengeDO::getKeyAuthorization);
    }

    @Override
    public void save(String token, String keyAuthorization) {
        challenges.deleteExpired();
        challenges.upsert(token, keyAuthorization);
    }

    @Override
    public void remove(String token) {
        challenges.delete(Wrappers.<AcmeChallengeDO>lambdaQuery().eq(AcmeChallengeDO::getToken, token));
    }
}
