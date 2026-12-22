package com.fairylandfuture.gateway.application.service;

import com.fairylandfuture.gateway.application.contract.result.user.ApiKeyResult;
import com.fairylandfuture.gateway.application.contract.result.user.CreatedApiKey;
import com.fairylandfuture.gateway.application.contract.shared.CurrentUser;
import com.fairylandfuture.gateway.application.testkit.GatewayFixture;
import com.fairylandfuture.gateway.common.enums.UserRole;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/**
 * 由 API Key 找到调用方。停用用户、修改角色见 UserTest,密钥过期和删除见 ApiKeyTest。
 */
class AuthenticationTest {

    private final GatewayFixture gateway = new GatewayFixture();

    private CurrentUser alice;
    private CreatedApiKey first;
    private CreatedApiKey second;

    @BeforeEach
    void createKeys() {
        alice = gateway.createUser("alice");
        first = gateway.apiKeyService.create(alice, alice.getUserId(), "first", null);
        second = gateway.apiKeyService.create(alice, alice.getUserId(), "second", null);
    }

    private Optional<CurrentUser> signIn(String key) {
        return gateway.authenticationService.authenticate(key);
    }

    private Instant lastUsedAt(CreatedApiKey key) {
        return gateway.apiKeyService.list(alice.getUserId()).stream()
                .filter(listed -> listed.getId() == key.getId()).findFirst().orElseThrow().getLastUsedAt();
    }

    @Test
    void builtInKeyIsTheBuiltInAdmin() {
        assertThat(signIn(GatewayFixture.ADMIN_KEY)).get().satisfies(caller -> {
            assertThat(caller.getUserId()).isEqualTo(1);
            assertThat(caller.getName()).isEqualTo("admin");
            assertThat(caller.getRole()).isEqualTo(UserRole.ADMIN);
            assertThat(caller.getKeyExpiresAt()).as("不过期,可以创建任何有效期的密钥").isNull();
        });
        assertThat(gateway.apiKeyService.list(1)).as("内置密钥来自 .env,不在密钥列表里").isEmpty();
    }

    /**
     * 改了 .env 的密钥并重启之后,原来的内置密钥不能再用。
     */
    @Test
    void builtInKeyFollowsTheSetting() {
        GatewayFixture restarted = gateway.restart(settings -> settings.adminKey("another-admin-key-0123456789"));

        assertThat(restarted.authenticationService.authenticate(GatewayFixture.ADMIN_KEY)).isEmpty();
        assertThat(restarted.authenticationService.authenticate("another-admin-key-0123456789")).get()
                .satisfies(caller -> assertThat(caller.getUserId()).isEqualTo(1));
        assertThat(restarted.authenticationService.authenticate(first.getKey())).as("用户的密钥不受影响").isPresent();
    }

    @Test
    void userKeysIdentifyTheirOwner() {
        assertThat(signIn(first.getKey())).get().satisfies(caller -> {
            assertThat(caller.getUserId()).isEqualTo(alice.getUserId());
            assertThat(caller.getName()).isEqualTo("alice");
            assertThat(caller.getRole()).isEqualTo(UserRole.USER);
            assertThat(caller.isAdmin()).isFalse();
            assertThat(caller.getKeyExpiresAt()).isNull();
        });
    }

    @Test
    void recordsWhenAKeyWasLastUsed() {
        assertThat(lastUsedAt(first)).isNull();

        signIn(first.getKey());

        assertThat(lastUsedAt(first)).isCloseTo(Instant.now(), within(1, ChronoUnit.MINUTES));
        assertThat(lastUsedAt(second)).as("只更新用到的那一个").isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "gwk_", "gwk_unknown", "test-admin-key"})
    void unknownKeysAreRejected(String key) {
        assertThat(signIn(key)).isEmpty();
        assertThat(lastUsedAt(first)).isNull();
    }

    /**
     * 列表、操作日志和运行日志里都能看到密钥的开头几位,它不能用来登录。
     */
    @Test
    void partsOfAKeyAreRejected() {
        String key = first.getKey();

        assertThat(signIn(key.substring(0, 10))).isEmpty();
        assertThat(signIn(key.substring(0, key.length() - 1))).isEmpty();
        assertThat(signIn(key + "x")).isEmpty();
        assertThat(lastUsedAt(first)).isNull();
    }
}
