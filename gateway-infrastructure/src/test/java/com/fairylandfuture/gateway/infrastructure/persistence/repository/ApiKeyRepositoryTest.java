package com.fairylandfuture.gateway.infrastructure.persistence.repository;

import com.fairylandfuture.gateway.common.enums.UserRole;
import com.fairylandfuture.gateway.domain.model.user.ApiKeyDomain;
import com.fairylandfuture.gateway.domain.model.user.UserDomain;
import com.fairylandfuture.gateway.domain.model.user.valueobject.ApiKeySecret;
import com.fairylandfuture.gateway.domain.model.user.valueobject.AuthenticatedKey;
import com.fairylandfuture.gateway.domain.model.user.valueobject.Caller;
import com.fairylandfuture.gateway.infrastructure.InfrastructureTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.assertj.core.api.Assertions.within;

/**
 * API Key 的存取,和按密钥找到调用方的那条查询。密钥的格式、临时密钥能创建什么样的密钥是领域层的规则,不在这里。
 */
class ApiKeyRepositoryTest extends InfrastructureTest {

    /**
     * 数据库的时间精确到微秒,用整秒的时间才能原样读回。
     */
    private static final Instant NEXT_YEAR = Instant.parse("2099-01-01T00:00:00Z");

    private long alice;
    private long bob;

    @BeforeEach
    void createUsers() {
        alice = user("alice");
        bob = user("bob");
    }

    @Test
    void storesOnlyHashAndPrefix() {
        ApiKeySecret secret = apiKey(alice, "default", NEXT_YEAR);

        String stored = jdbc.sql("select api_keys::text from api_keys where user_id = ?").param(alice)
                .query(String.class).single();
        assertThat(stored).doesNotContain(secret.getValue()).contains(secret.prefix());
        assertThat(jdbc.sql("select hash from api_keys where user_id = ?").param(alice).query(byte[].class).single())
                .isEqualTo(secret.hash());
        assertThat(apiKeys.findAll(alice)).singleElement().satisfies(key -> {
            assertThat(key.getUserId()).isEqualTo(alice);
            assertThat(key.getName()).isEqualTo("default");
            assertThat(key.getPrefix()).isEqualTo(secret.prefix());
            assertThat(key.getExpiresAt()).isEqualTo(NEXT_YEAR);
            assertThat(key.getLastUsedAt()).isNull();
            assertThat(key.getCreatedAt()).isNotNull();
        });
    }

    @Test
    void listsKeysOfOneUserInOrder() {
        apiKey(alice, "first", null);
        apiKey(bob, "other", null);
        apiKey(alice, "second", NEXT_YEAR);

        assertThat(apiKeys.findAll(alice)).extracting(ApiKeyDomain::getId, ApiKeyDomain::getName,
                        ApiKeyDomain::getExpiresAt)
                .containsExactly(tuple(idOf("first"), "first", null), tuple(idOf("second"), "second", NEXT_YEAR));
        assertThat(apiKeys.findAll(bob)).extracting(ApiKeyDomain::getName).containsExactly("other");
        assertThat(apiKeys.findAll(ADMIN)).as("内置管理员的密钥不在数据库里").isEmpty();
    }

    @Test
    void findsValidKeyWithItsUser() {
        ApiKeySecret permanent = apiKey(alice, "ci", null);
        ApiKeySecret temporary = apiKey(alice, "t", NEXT_YEAR);
        ApiKeySecret other = apiKey(bob, "default", null);

        assertThat(apiKeys.findValid(permanent)).get().satisfies(found -> {
            assertThat(found.getKeyId()).isEqualTo(idOf("ci"));
            assertThat(found.getCaller()).extracting(Caller::getUserId, Caller::getName, Caller::getRole,
                    Caller::getKeyExpiresAt).containsExactly(alice, "alice", UserRole.USER, null);
        });
        // 临时密钥不能创建有效期更长的密钥,应用层靠这个时间判断
        assertThat(apiKeys.findValid(temporary)).get().satisfies(found -> {
            assertThat(found.getKeyId()).isEqualTo(idOf("t"));
            assertThat(found.getCaller().getKeyExpiresAt()).isEqualTo(NEXT_YEAR);
        });
        assertThat(apiKeys.findValid(other)).get().extracting(found -> found.getCaller().getName()).isEqualTo("bob");
        assertThat(apiKeys.findValid(ApiKeySecret.generate())).as("没有保存过的密钥").isEmpty();
        assertThat(apiKeys.findValid(new ApiKeySecret(permanent.prefix()))).as("只有前缀不够").isEmpty();
    }

    @Test
    void expiredKeysAreNotValid() {
        ApiKeySecret temporary = apiKey(alice, "t", Instant.now().plus(Duration.ofDays(1)));
        ApiKeySecret permanent = apiKey(alice, "p", null);
        ApiKeySecret old = apiKey(alice, "old", Instant.now().minusSeconds(60));
        assertThat(apiKeys.findValid(temporary)).isPresent();
        assertThat(apiKeys.findValid(old)).isEmpty();

        jdbc.sql("update api_keys set expires_at = now() - interval '1 second' where name = 't'").update();

        assertThat(apiKeys.findValid(temporary)).isEmpty();
        assertThat(apiKeys.findValid(permanent)).as("同一个用户不过期的密钥不受影响").isPresent();
        assertThat(apiKeys.findAll(alice)).as("过期的密钥还在列表里").hasSize(3);
    }

    @Test
    void keysOfDisabledUsersAreNotValid() {
        ApiKeySecret secret = apiKey(alice, "default", null);
        ApiKeySecret other = apiKey(bob, "default", null);

        modify(alice, UserRole.USER, false);
        assertThat(apiKeys.findValid(secret)).isEmpty();
        assertThat(apiKeys.findValid(other)).as("别的用户不受影响").isPresent();
        assertThat(apiKeys.findAll(alice)).as("密钥没有删除").hasSize(1);

        modify(alice, UserRole.USER, true);
        assertThat(apiKeys.findValid(secret)).isPresent();
    }

    /**
     * 角色每次都从用户表读取,修改后下一个请求就生效。
     */
    @Test
    void validKeyCarriesTheCurrentRole() {
        ApiKeySecret secret = apiKey(alice, "default", null);
        assertThat(roleOf(secret)).isEqualTo(UserRole.USER);

        modify(alice, UserRole.ADMIN, true);
        assertThat(roleOf(secret)).isEqualTo(UserRole.ADMIN);

        modify(alice, UserRole.USER, true);
        assertThat(roleOf(secret)).isEqualTo(UserRole.USER);
    }

    /**
     * 每个请求都会调用,所以一分钟内只写一次。
     */
    @Test
    void touchRecordsLastUseAtMostOncePerMinute() {
        apiKey(alice, "used", null);
        apiKey(alice, "unused", null);
        long used = idOf("used");
        assertThat(lastUsedAt("used")).isNull();

        apiKeys.touch(used);
        Instant first = lastUsedAt("used");
        assertThat(first).isCloseTo(Instant.now(), within(1, ChronoUnit.MINUTES));

        apiKeys.touch(used);
        assertThat(lastUsedAt("used")).as("一分钟内不再写").isEqualTo(first);

        jdbc.sql("update api_keys set last_used_at = now() - interval '61 seconds' where id = ?").param(used).update();
        Instant stale = lastUsedAt("used");
        apiKeys.touch(used);
        assertThat(lastUsedAt("used")).as("过了一分钟再写").isAfter(stale);
        assertThat(lastUsedAt("unused")).as("别的密钥不变").isNull();
    }

    @Test
    void removesOnlyKeysOfTheOwner() {
        ApiKeySecret first = apiKey(alice, "first", null);
        ApiKeySecret second = apiKey(alice, "second", null);
        ApiKeySecret other = apiKey(bob, "other", null);

        long firstId = idOf("first");

        assertThat(apiKeys.remove(firstId, bob)).as("别人的密钥").isFalse();
        assertThat(apiKeys.findValid(first)).isPresent();

        assertThat(apiKeys.remove(firstId, alice)).isTrue();
        assertThat(apiKeys.findValid(first)).as("删除后立即失效").isEmpty();
        assertThat(apiKeys.findValid(second)).as("同一个用户的其他密钥不受影响").isPresent();
        assertThat(apiKeys.remove(firstId, alice)).as("已经删除").isFalse();

        // 管理员删除时不限制所属用户
        assertThat(apiKeys.remove(idOf("other"), null)).isTrue();
        assertThat(apiKeys.findValid(other)).isEmpty();
        assertThat(apiKeys.remove(99, null)).as("不存在").isFalse();
        assertThat(apiKeys.findAll(alice)).extracting(ApiKeyDomain::getName).containsExactly("second");
    }

    private long idOf(String name) {
        return jdbc.sql("select id from api_keys where name = ?").param(name).query(Long.class).single();
    }

    private Instant lastUsedAt(String name) {
        return apiKeys.findAll(alice).stream().filter(key -> key.getName().equals(name)).findFirst().orElseThrow()
                .getLastUsedAt();
    }

    private UserRole roleOf(ApiKeySecret secret) {
        return apiKeys.findValid(secret).map(AuthenticatedKey::getCaller).map(Caller::getRole).orElseThrow();
    }

    private void modify(long id, UserRole role, boolean enabled) {
        UserDomain user = users.findById(id).orElseThrow();
        user.modify(role, enabled);
        users.update(user);
    }
}
