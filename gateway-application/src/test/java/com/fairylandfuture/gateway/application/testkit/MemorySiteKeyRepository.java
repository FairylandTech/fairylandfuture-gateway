package com.fairylandfuture.gateway.application.testkit;

import com.fairylandfuture.gateway.application.testkit.Rows.SiteKeyRow;
import com.fairylandfuture.gateway.domain.model.site.SiteKeyDomain;
import com.fairylandfuture.gateway.domain.model.site.valueobject.SiteAccessKey;
import com.fairylandfuture.gateway.domain.model.site.valueobject.SiteKeySecret;
import com.fairylandfuture.gateway.domain.repository.SiteKeyRepository;

import java.util.List;
import java.util.Optional;

final class MemorySiteKeyRepository implements SiteKeyRepository {

    private final MemoryDatabase database;

    MemorySiteKeyRepository(MemoryDatabase database) {
        this.database = database;
    }

    private static SiteKeyDomain toDomain(SiteKeyRow row) {
        return SiteKeyDomain.builder().id(row.id).siteId(row.siteId).name(row.name).prefix(row.prefix)
                .enabled(row.enabled).createdAt(row.createdAt).updatedAt(row.updatedAt).build();
    }

    @Override
    public List<SiteAccessKey> findAllWithSecret() {
        return database.siteKeys.stream()
                .map(row -> new SiteAccessKey(row.id, row.siteId, new SiteKeySecret(row.secret))).toList();
    }

    @Override
    public List<SiteKeyDomain> findAll(long siteId) {
        return database.siteKeys.stream().filter(row -> row.siteId == siteId)
                .map(MemorySiteKeyRepository::toDomain).toList();
    }

    @Override
    public Optional<SiteKeyDomain> find(long siteId, long keyId) {
        return database.siteKeys.find(row -> row.id == keyId && row.siteId == siteId)
                .map(MemorySiteKeyRepository::toDomain);
    }

    @Override
    public long add(long siteId, String name, SiteKeySecret secret) {
        SiteKeyRow row = new SiteKeyRow();
        row.siteId = siteId;
        row.name = name;
        row.prefix = secret.prefix();
        row.secret = secret.getValue();
        return database.siteKeys.insert(row).id;
    }

    @Override
    public void remove(long keyId) {
        database.siteKeys.delete(row -> row.id == keyId);
    }
}
