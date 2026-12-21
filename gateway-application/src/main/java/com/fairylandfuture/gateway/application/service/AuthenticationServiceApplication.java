package com.fairylandfuture.gateway.application.service;

import com.fairylandfuture.gateway.application.contract.shared.CurrentUser;
import com.fairylandfuture.gateway.domain.model.user.UserDomain;
import com.fairylandfuture.gateway.domain.model.user.valueobject.ApiKeySecret;
import com.fairylandfuture.gateway.domain.model.user.valueobject.BuiltInKey;
import com.fairylandfuture.gateway.domain.model.user.valueobject.Caller;
import com.fairylandfuture.gateway.domain.repository.ApiKeyRepository;
import com.fairylandfuture.gateway.domain.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.Optional;

/**
 * 由 API Key 找到调用方。
 */
@Service
@RequiredArgsConstructor
public class AuthenticationServiceApplication {

    private final ApiKeyRepository keys;
    private final UserRepository users;
    private final BuiltInKey builtInKey;

    public Optional<CurrentUser> authenticate(String key) {
        ApiKeySecret secret = new ApiKeySecret(key);
        if (builtInKey.matches(secret)) {
            return users.findById(UserDomain.BUILT_IN_ID)
                    .map(user -> CurrentUser.of(new Caller(user.getId(), user.getName(), user.getRole(), null)));
        }
        return keys.findValid(secret).map(match -> {
            keys.touch(match.getKeyId());
            return CurrentUser.of(match.getCaller());
        });
    }
}
