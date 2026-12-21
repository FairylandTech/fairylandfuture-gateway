package com.fairylandfuture.gateway.application.service;

import com.fairylandfuture.gateway.application.contract.result.site.CreatedSiteKey;
import com.fairylandfuture.gateway.application.contract.result.site.SiteKeyResult;
import com.fairylandfuture.gateway.application.port.AuditNotes;
import com.fairylandfuture.gateway.application.publish.ConfigPublisher;
import com.fairylandfuture.gateway.common.exception.DomainException;
import com.fairylandfuture.gateway.domain.model.site.SiteKeyDomain;
import com.fairylandfuture.gateway.domain.model.site.valueobject.SiteKeySecret;
import com.fairylandfuture.gateway.domain.repository.SiteKeyRepository;
import com.fairylandfuture.gateway.domain.repository.SiteRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 站点的访问密钥。由 Kong 验证,所以添加和删除都要重新下发配置。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SiteKeyServiceApplication {

    private final SiteKeyRepository keys;
    private final SiteRepository sites;
    private final ConfigPublisher publisher;
    private final AuditNotes audit;

    public List<SiteKeyResult> list(long siteId) {
        checkSite(siteId);
        return keys.findAll(siteId).stream().map(SiteKeyResult::of).toList();
    }

    public CreatedSiteKey create(long siteId, String name) {
        SiteKeySecret secret = SiteKeySecret.generate();
        SiteKeyDomain created = publisher.change(() -> {
            checkSite(siteId);
            return noted(find(siteId, keys.add(siteId, name, secret)));
        });
        log.info("已为站点 {} 创建访问密钥 {}({}…)", siteId, created.getId(), created.getPrefix());
        return new CreatedSiteKey(created.getId(), name, secret.getValue());
    }

    public void delete(long siteId, long keyId) {
        publisher.change(() -> {
            noted(find(siteId, keyId));
            keys.remove(keyId);
            return null;
        });
        log.info("站点 {} 的访问密钥 {} 已删除", siteId, keyId);
    }

    private SiteKeyDomain find(long siteId, long keyId) {
        return keys.find(siteId, keyId).orElseThrow(() -> DomainException.notFound("访问密钥不存在:" + keyId));
    }

    private void checkSite(long siteId) {
        if (sites.findById(siteId).isEmpty()) {
            throw DomainException.siteNotFound(siteId);
        }
    }

    private SiteKeyDomain noted(SiteKeyDomain key) {
        audit.note(key.describe());
        return key;
    }
}
