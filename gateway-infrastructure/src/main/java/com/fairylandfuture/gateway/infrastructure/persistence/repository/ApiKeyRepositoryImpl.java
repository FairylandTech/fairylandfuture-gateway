package com.fairylandfuture.gateway.infrastructure.persistence.repository;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fairylandfuture.gateway.domain.model.user.ApiKeyDomain;
import com.fairylandfuture.gateway.domain.model.user.valueobject.ApiKeySecret;
import com.fairylandfuture.gateway.domain.model.user.valueobject.AuthenticatedKey;
import com.fairylandfuture.gateway.domain.model.user.valueobject.Caller;
import com.fairylandfuture.gateway.domain.repository.ApiKeyRepository;
import com.fairylandfuture.gateway.infrastructure.persistence.dataobject.user.ApiKeyDO;
import com.fairylandfuture.gateway.infrastructure.persistence.mapper.ApiKeyMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
@RequiredArgsConstructor
class ApiKeyRepositoryImpl implements ApiKeyRepository {

    private final ApiKeyMapper keys;

    @Override
    public List<ApiKeyDomain> findAll(long userId) {
        return keys.selectList(Wrappers.<ApiKeyDO>lambdaQuery()
                        .eq(ApiKeyDO::getUserId, userId).orderByAsc(ApiKeyDO::getId)).stream()
                .map(row -> ApiKeyDomain.builder()
                        .id(row.getId())
                        .userId(row.getUserId())
                        .name(row.getName())
                        .prefix(row.getPrefix())
                        .expiresAt(row.getExpiresAt())
                        .lastUsedAt(row.getLastUsedAt())
                        .enabled(row.getEnabled())
                        .createdAt(row.getCreatedAt())
                        .updatedAt(row.getUpdatedAt())
                        .build())
                .toList();
    }

    @Override
    public Optional<AuthenticatedKey> findValid(ApiKeySecret secret) {
        return Optional.ofNullable(keys.selectValid(secret.hash()))
                .map(row -> new AuthenticatedKey(row.getKeyId(),
                        new Caller(row.getUserId(), row.getUserName(), row.getRole(), row.getExpiresAt())));
    }

    @Override
    public long add(ApiKeyDomain key, ApiKeySecret secret) {
        ApiKeyDO row = new ApiKeyDO();
        row.setUserId(key.getUserId());
        row.setName(key.getName());
        row.setPrefix(key.getPrefix());
        row.setHash(secret.hash());
        row.setExpiresAt(key.getExpiresAt());
        keys.insert(row);
        return row.getId();
    }

    @Override
    public void touch(long keyId) {
        keys.touch(keyId);
    }

    @Override
    public boolean remove(long keyId, Long ownerId) {
        return keys.delete(Wrappers.<ApiKeyDO>lambdaQuery()
                .eq(ApiKeyDO::getId, keyId).eq(ownerId != null, ApiKeyDO::getUserId, ownerId)) > 0;
    }
}
