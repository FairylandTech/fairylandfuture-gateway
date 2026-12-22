package com.fairylandfuture.gateway.application.service;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fairylandfuture.gateway.application.contract.result.user.ApiKeyResult;
import com.fairylandfuture.gateway.application.contract.result.user.CreatedApiKey;
import com.fairylandfuture.gateway.application.contract.shared.CurrentUser;
import com.fairylandfuture.gateway.application.testkit.GatewayFixture;
import com.fairylandfuture.gateway.application.testkit.Rows.ApiKeyRow;
import com.fairylandfuture.gateway.common.enums.ErrorCode;
import com.fairylandfuture.gateway.common.exception.DomainException.Type;
import com.fairylandfuture.gateway.domain.model.user.valueobject.ApiKeySecret;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

import static com.fairylandfuture.gateway.application.testkit.DomainAssertions.assertRejected;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * API Key 的创建、有效期和删除。
 */
class ApiKeyTest {

    private final GatewayFixture gateway = new GatewayFixture();
    private final Logger serviceLogger = (Logger) LoggerFactory.getLogger(ApiKeyServiceApplication.class);
    private final ListAppender<ILoggingEvent> logged = new ListAppender<>();

    private CurrentUser alice;
    private CurrentUser bob;

    @BeforeEach
    void createUsers() {
        alice = gateway.createUser("alice");
        bob = gateway.createUser("bob");
        gateway.audit.clear();
        logged.start();
        serviceLogger.addAppender(logged);
    }

    @AfterEach
    void stopCapturingLogs() {
        serviceLogger.detachAppender(logged);
    }

    private CreatedApiKey create(CurrentUser caller, String name, Instant expiresAt) {
        return gateway.apiKeyService.create(caller, caller.getUserId(), name, expiresAt);
    }

    private Optional<CurrentUser> signIn(String key) {
        return gateway.authenticationService.authenticate(key);
    }

    @Test
    void storesOnlyHashOfKeys() {
        CreatedApiKey created = create(alice, "ci", null);

        String key = created.getKey();
        String prefix = key.substring(0, 10);
        assertThat(key).startsWith("gwk_").hasSize(47);
        ApiKeyRow stored = gateway.database.apiKeys.get(created.getId());
        assertThat(stored.userId).isEqualTo(alice.getUserId());
        assertThat(stored.name).isEqualTo("ci");
        assertThat(stored.prefix).as("只留下用来辨认的开头几位").isEqualTo(prefix);
        assertThat(stored.hash).as("交给仓储的就是返回给调用方的那个密钥").isEqualTo(new ApiKeySecret(key).hash());
        assertThat(gateway.apiKeyService.list(alice.getUserId())).singleElement().satisfies(listed -> {
            assertThat(listed.getId()).isEqualTo(created.getId());
            assertThat(listed.getName()).isEqualTo("ci");
            assertThat(listed.getPrefix()).isEqualTo(prefix);
            assertThat(listed.getCreatedAt()).isNotNull();
            assertThat(listed.getExpiresAt()).isNull();
            assertThat(listed.getLastUsedAt()).isNull();
        });
        assertThat(create(alice, "ci", null).getKey()).as("名称可以重复,密钥每次都不同").isNotEqualTo(key);
    }

    @Test
    void usersManageTheirOwnKeys() {
        CreatedApiKey created = create(alice, "ci", null);

        assertThat(created.getName()).isEqualTo("ci");
        assertThat(created.getExpiresAt()).isNull();
        assertThat(signIn(created.getKey())).get()
                .satisfies(caller -> assertThat(caller.getName()).isEqualTo("alice"));
        assertThat(gateway.apiKeyService.list(bob.getUserId())).as("别人的列表里没有").isEmpty();

        // 别人的密钥和不存在的密钥,除编号外没有区别
        assertRejected(() -> gateway.apiKeyService.delete(bob, created.getId()), Type.NOT_FOUND, ErrorCode.NOT_FOUND)
                .withMessage("API Key 不存在:" + created.getId());
        assertRejected(() -> gateway.apiKeyService.delete(bob, 99), Type.NOT_FOUND, ErrorCode.NOT_FOUND)
                .withMessage("API Key 不存在:99");
        assertThat(signIn(created.getKey())).as("没有被别人删除").isPresent();

        gateway.apiKeyService.delete(alice, created.getId());

        assertThat(signIn(created.getKey())).as("删除后立即失效").isEmpty();
        assertThat(gateway.apiKeyService.list(alice.getUserId())).isEmpty();
        assertRejected(() -> gateway.apiKeyService.delete(alice, created.getId()), Type.NOT_FOUND,
                ErrorCode.NOT_FOUND);
    }

    @Test
    void adminsManageKeysOfAnyUser() {
        CreatedApiKey forAlice = gateway.apiKeyService.create(gateway.admin, alice.getUserId(), "default", null);

        assertThat(signIn(forAlice.getKey())).as("密钥属于指定的用户,不属于创建它的管理员").get()
                .satisfies(caller -> assertThat(caller.getUserId()).isEqualTo(alice.getUserId()));
        assertThat(gateway.apiKeyService.list(alice.getUserId())).extracting(ApiKeyResult::getName)
                .containsExactly("default");
        assertThat(gateway.apiKeyService.list(gateway.admin.getUserId())).isEmpty();

        gateway.apiKeyService.delete(gateway.admin, forAlice.getId());

        assertThat(signIn(forAlice.getKey())).isEmpty();
    }

    /**
     * 否则临时密钥泄露后,可以用它换一个长期有效的密钥。
     */
    @Test
    void temporaryKeysCannotCreateLongerLivedKeys() {
        Instant expiresAt = Instant.now().plus(Duration.ofDays(1));
        CreatedApiKey temporary = create(alice, "t", expiresAt);
        assertThat(temporary.getExpiresAt()).isEqualTo(expiresAt);
        CurrentUser caller = signIn(temporary.getKey()).orElseThrow();
        assertThat(caller.getKeyExpiresAt()).isEqualTo(expiresAt);

        assertRejected(() -> create(caller, "x", null), Type.INVALID, ErrorCode.VALIDATION_FAILED)
                .withMessage("新密钥的过期时间不能晚于当前使用的密钥:" + expiresAt);
        assertRejected(() -> create(caller, "x", expiresAt.plusSeconds(60)), Type.INVALID,
                ErrorCode.VALIDATION_FAILED);
        assertThat(gateway.database.apiKeys.size()).as("被拒绝的没有保存").isEqualTo(1);

        CreatedApiKey shorter = create(caller, "x", expiresAt.minusSeconds(60));

        assertThat(shorter.getExpiresAt()).isEqualTo(expiresAt.minusSeconds(60));
        assertThat(signIn(shorter.getKey()).orElseThrow().getKeyExpiresAt()).isEqualTo(expiresAt.minusSeconds(60));
        assertThat(create(caller, "x", expiresAt).getExpiresAt()).as("一样长的可以").isEqualTo(expiresAt);
    }

    /**
     * 限制跟着调用方所用的密钥走,与密钥是给谁创建的无关。
     */
    @Test
    void temporaryAdminKeysAreLimitedForOtherUsersToo() {
        Instant expiresAt = Instant.now().plus(Duration.ofHours(1));
        String temporary = create(gateway.admin, "t", expiresAt).getKey();
        CurrentUser caller = signIn(temporary).orElseThrow();

        assertRejected(() -> gateway.apiKeyService.create(caller, alice.getUserId(), "x", null), Type.INVALID,
                ErrorCode.VALIDATION_FAILED);
        assertThat(gateway.apiKeyService.list(alice.getUserId())).isEmpty();
    }

    @Test
    void rejectsExpiryInThePast() {
        assertRejected(() -> create(alice, "x", Instant.parse("2020-01-01T00:00:00Z")), Type.INVALID,
                ErrorCode.VALIDATION_FAILED).withMessage("过期时间必须晚于现在");
        assertThat(gateway.database.apiKeys.size()).isZero();
        assertThat(gateway.audit.notes()).isEmpty();
    }

    @Test
    void expiredKeysStopWorking() {
        CreatedApiKey temporary = create(alice, "t", Instant.now().plus(Duration.ofDays(1)));
        CreatedApiKey permanent = create(alice, "p", null);
        assertThat(signIn(temporary.getKey())).isPresent();

        gateway.database.apiKeys.get(temporary.getId()).expiresAt = Instant.now().minusSeconds(1);

        assertThat(signIn(temporary.getKey())).isEmpty();
        assertThat(signIn(permanent.getKey())).as("同一个用户的其他密钥不受影响").isPresent();
        assertThat(gateway.apiKeyService.list(alice.getUserId())).as("过期的密钥还在列表里,由用户自己删除")
                .extracting(ApiKeyResult::getName).containsExactly("t", "p");
    }

    /**
     * 操作日志和运行日志会给管理员看,只能出现用来辨认的开头几位。
     */
    @Test
    void neverLogsKeys() {
        CreatedApiKey created = create(alice, "ci", Instant.now().plus(Duration.ofDays(1)));

        String key = created.getKey();
        String prefix = key.substring(0, 10);
        assertThat(gateway.audit.notes()).containsExactly("API Key ci(" + prefix + "…)");
        assertThat(logged.list).singleElement().satisfies(event -> assertThat(event.getFormattedMessage())
                .isEqualTo("已为用户 " + alice.getUserId() + " 创建 API Key " + created.getId() + "(" + prefix
                        + "…),过期时间 " + created.getExpiresAt())
                .doesNotContain(key));

        gateway.apiKeyService.delete(alice, created.getId());

        assertThat(logged.list).extracting(ILoggingEvent::getFormattedMessage).hasSize(2)
                .noneMatch(message -> message.contains(key));
    }
}
