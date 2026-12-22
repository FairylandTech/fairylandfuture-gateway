package com.fairylandfuture.gateway.application.testkit;

import com.fairylandfuture.gateway.application.testkit.Rows.AcmeChallengeRow;
import com.fairylandfuture.gateway.domain.repository.ChallengeRepository;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

final class MemoryChallengeRepository implements ChallengeRepository {

    private final MemoryDatabase database;

    MemoryChallengeRepository(MemoryDatabase database) {
        this.database = database;
    }

    @Override
    public Optional<String> findKeyAuthorization(String token) {
        return find(token).map(row -> row.keyAuthorization);
    }

    @Override
    public void save(String token, String keyAuthorization) {
        Instant now = database.now();
        // 验证结束时没有删掉的应答最多保留 1 天
        database.acmeChallenges.delete(row -> row.createdAt.isBefore(now.minus(Duration.ofDays(1))));
        Optional<AcmeChallengeRow> existing = find(token);
        if (existing.isPresent()) {
            database.acmeChallenges.nextId(); // on conflict do update 也会用掉一个编号
            database.acmeChallenges.update(existing.get(), row -> {
                row.keyAuthorization = keyAuthorization;
                row.updatedAt = now;
            });
            return;
        }
        AcmeChallengeRow row = new AcmeChallengeRow();
        row.token = token;
        row.keyAuthorization = keyAuthorization;
        database.acmeChallenges.insert(row);
    }

    @Override
    public void remove(String token) {
        database.acmeChallenges.delete(row -> row.token.equals(token));
    }

    private Optional<AcmeChallengeRow> find(String token) {
        return database.acmeChallenges.find(row -> row.token.equals(token));
    }
}
