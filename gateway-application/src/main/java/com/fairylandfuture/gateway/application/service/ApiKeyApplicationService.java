package com.fairylandfuture.gateway.application.service;

import com.fairylandfuture.gateway.application.contract.result.user.ApiKeyResult;
import com.fairylandfuture.gateway.application.contract.result.user.CreatedApiKey;
import com.fairylandfuture.gateway.application.contract.shared.CurrentUser;
import com.fairylandfuture.gateway.application.port.AuditNotes;
import com.fairylandfuture.gateway.common.exception.DomainException;
import com.fairylandfuture.gateway.domain.model.user.ApiKeyDomain;
import com.fairylandfuture.gateway.domain.model.user.valueobject.ApiKeySecret;
import com.fairylandfuture.gateway.domain.repository.ApiKeyRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;

@Slf4j
@Service
@RequiredArgsConstructor
public class ApiKeyApplicationService {

    private final ApiKeyRepository keys;
    private final AuditNotes audit;

    public List<ApiKeyResult> list(long userId) {
        return keys.findAll(userId).stream().map(ApiKeyResult::of).toList();
    }

    public CreatedApiKey create(CurrentUser caller, long userId, String name, Instant expiresAt) {
        ApiKeySecret secret = ApiKeySecret.generate();
        ApiKeyDomain key = ApiKeyDomain.create(caller.toDomain(), userId, name, secret, expiresAt);
        long id = keys.add(key, secret);
        audit.note(key.describe());
        log.info("已为用户 {} 创建 API Key {}({}…),过期时间 {}", userId, id, key.getPrefix(),
                expiresAt == null ? "无" : expiresAt);
        return new CreatedApiKey(id, name, secret.getValue(), expiresAt);
    }

    /**
     * 管理员可以删除任何人的密钥。
     */
    public void delete(CurrentUser caller, long keyId) {
        if (!keys.remove(keyId, caller.isAdmin() ? null : caller.getUserId())) {
            throw DomainException.notFound("API Key 不存在:" + keyId);
        }
        log.info("API Key {} 已删除", keyId);
    }
}
