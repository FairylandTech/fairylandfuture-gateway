package com.fairylandfuture.gateway.application.testkit;

import com.fairylandfuture.gateway.application.testkit.Rows.ApiKeyRow;
import com.fairylandfuture.gateway.domain.model.user.ApiKeyDomain;
import com.fairylandfuture.gateway.domain.model.user.valueobject.ApiKeySecret;
import com.fairylandfuture.gateway.domain.model.user.valueobject.AuthenticatedKey;
import com.fairylandfuture.gateway.domain.model.user.valueobject.Caller;
import com.fairylandfuture.gateway.domain.repository.ApiKeyRepository;

import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

final class MemoryApiKeyRepository implements ApiKeyRepository {

    private final MemoryDatabase database;

    MemoryApiKeyRepository(MemoryDatabase database) {
        this.database = database;
    }

    @Override
    public List<ApiKeyDomain> findAll(long userId) {
        return database.apiKeys.stream().filter(row -> row.userId == userId)
                .map(row -> ApiKeyDomain.builder().id(row.id).userId(row.userId).name(row.name).prefix(row.prefix)
                        .expiresAt(row.expiresAt).lastUsedAt(row.lastUsedAt).enabled(row.enabled)
                        .createdAt(row.createdAt).updatedAt(row.updatedAt).build())
                .toList();
    }

    @Override
    public Optional<AuthenticatedKey> findValid(ApiKeySecret secret) {
        byte[] hash = secret.hash();
        Instant now = database.now();
        return database.apiKeys.find(row -> Arrays.equals(row.hash, hash))
                .filter(key -> key.expiresAt == null || key.expiresAt.isAfter(now))
                .flatMap(key -> database.users.find(user -> user.id == key.userId && user.enabled)
                        .map(user -> new AuthenticatedKey(key.id,
                                new Caller(user.id, user.name, user.role, key.expiresAt))));
    }

    @Override
    public long add(ApiKeyDomain key, ApiKeySecret secret) {
        ApiKeyRow row = new ApiKeyRow();
        row.userId = key.getUserId();
        row.name = key.getName();
        row.prefix = key.getPrefix();
        row.hash = secret.hash();
        row.expiresAt = key.getExpiresAt();
        return database.apiKeys.insert(row).id;
    }

    @Override
    public void touch(long keyId) {
        Instant now = database.now();
        // 每分钟最多更新一次,updated_at 不变
        database.apiKeys.find(row -> row.id == keyId)
                .filter(row -> row.lastUsedAt == null || row.lastUsedAt.isBefore(now.minus(Duration.ofMinutes(1))))
                .ifPresent(row -> row.lastUsedAt = now);
    }

    @Override
    public boolean remove(long keyId, Long ownerId) {
        return database.apiKeys.delete(row -> row.id == keyId && (ownerId == null || row.userId == ownerId)) > 0;
    }
}
