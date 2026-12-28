package com.fairylandfuture.gateway.infrastructure.persistence.repository;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fairylandfuture.gateway.domain.model.site.SiteKeyDomain;
import com.fairylandfuture.gateway.domain.model.site.valueobject.SiteAccessKey;
import com.fairylandfuture.gateway.domain.model.site.valueobject.SiteKeySecret;
import com.fairylandfuture.gateway.domain.repository.SiteKeyRepository;
import com.fairylandfuture.gateway.infrastructure.persistence.dataobject.site.SiteKeyDO;
import com.fairylandfuture.gateway.infrastructure.persistence.mapper.SiteKeyMapper;
import com.fairylandfuture.gateway.infrastructure.shared.SecretCipher;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
@RequiredArgsConstructor
class SiteKeyRepositoryImpl implements SiteKeyRepository {

    private final SiteKeyMapper keys;
    private final SecretCipher cipher;

    /**
     * 加密时密钥还没有编号,用站点编号和密钥的开头表示它属于哪条记录。
     */
    private static String cipherOwner(long siteId, String prefix) {
        return "site-key:" + siteId + ":" + prefix;
    }

    private static SiteKeyDomain toDomain(SiteKeyDO row) {
        return SiteKeyDomain.builder()
                .id(row.getId())
                .siteId(row.getSiteId())
                .name(row.getName())
                .prefix(row.getPrefix())
                .enabled(row.getEnabled())
                .createdAt(row.getCreatedAt())
                .updatedAt(row.getUpdatedAt())
                .build();
    }

    @Override
    public List<SiteAccessKey> findAllWithSecret() {
        return keys.selectList(Wrappers.<SiteKeyDO>lambdaQuery().orderByAsc(SiteKeyDO::getId)).stream()
                .map(row -> new SiteAccessKey(row.getId(), row.getSiteId(), new SiteKeySecret(
                        cipher.decrypt(cipherOwner(row.getSiteId(), row.getPrefix()), row.getSecret()))))
                .toList();
    }

    @Override
    public List<SiteKeyDomain> findAll(long siteId) {
        return keys.selectList(Wrappers.<SiteKeyDO>lambdaQuery()
                        .eq(SiteKeyDO::getSiteId, siteId).orderByAsc(SiteKeyDO::getId)).stream()
                .map(SiteKeyRepositoryImpl::toDomain).toList();
    }

    @Override
    public Optional<SiteKeyDomain> find(long siteId, long keyId) {
        return Optional.ofNullable(keys.selectOne(Wrappers.<SiteKeyDO>lambdaQuery()
                        .eq(SiteKeyDO::getId, keyId).eq(SiteKeyDO::getSiteId, siteId)))
                .map(SiteKeyRepositoryImpl::toDomain);
    }

    @Override
    public long add(long siteId, String name, SiteKeySecret secret) {
        SiteKeyDO row = new SiteKeyDO();
        row.setSiteId(siteId);
        row.setName(name);
        row.setPrefix(secret.prefix());
        row.setSecret(cipher.encrypt(cipherOwner(siteId, secret.prefix()), secret.getValue()));
        keys.insert(row);
        return row.getId();
    }

    @Override
    public void remove(long keyId) {
        keys.deleteById(keyId);
    }
}
