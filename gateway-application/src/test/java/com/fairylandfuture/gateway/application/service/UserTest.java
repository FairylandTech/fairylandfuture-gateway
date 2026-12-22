package com.fairylandfuture.gateway.application.service;

import com.fairylandfuture.gateway.application.contract.result.user.UserResult;
import com.fairylandfuture.gateway.application.contract.shared.CurrentUser;
import com.fairylandfuture.gateway.application.testkit.GatewayFixture;
import com.fairylandfuture.gateway.application.testkit.Rows.UserRow;
import com.fairylandfuture.gateway.common.enums.ErrorCode;
import com.fairylandfuture.gateway.common.enums.UserRole;
import com.fairylandfuture.gateway.common.exception.DomainException;
import com.fairylandfuture.gateway.common.exception.DomainException.Type;
import com.fairylandfuture.gateway.domain.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static com.fairylandfuture.gateway.application.testkit.Commands.proxy;
import static com.fairylandfuture.gateway.application.testkit.Commands.site;
import static com.fairylandfuture.gateway.application.testkit.DomainAssertions.assertRejected;
import static com.fairylandfuture.gateway.application.testkit.FakeProxyServer.hasSiteDomain;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * 用户的创建、修改和删除,以及它们对登录的影响。
 */
class UserTest {

    private final GatewayFixture gateway = new GatewayFixture();

    private CurrentUser alice;
    private String aliceKey;

    /**
     * 每次按用户名查询之后执行 afterLookup,其余的调用原样交给 users。
     */
    private static UserRepository afterEachLookup(UserRepository users, Callable<?> afterLookup) {
        return (UserRepository) Proxy.newProxyInstance(UserRepository.class.getClassLoader(),
                new Class<?>[]{UserRepository.class}, (proxy, method, args) -> {
                    try {
                        Object result = method.invoke(users, args);
                        if (method.getName().equals("findByName")) {
                            afterLookup.call();
                        }
                        return result;
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }

    @BeforeEach
    void createAlice() {
        gateway.createUpstream("web", "web:80");
        alice = gateway.createUser("alice");
        aliceKey = gateway.apiKeyService.create(gateway.admin, alice.getUserId(), "default", null).getKey();
        gateway.audit.clear();
    }

    private Optional<CurrentUser> signIn(String key) {
        return gateway.authenticationService.authenticate(key);
    }

    private void createSiteOfAlice() {
        gateway.siteService.create(alice, site("a.example.com", proxy("/", "web")).build());
        gateway.audit.clear();
    }

    @Test
    void createsEnabledUsers() {
        UserResult created = gateway.userService.create("bob", UserRole.ADMIN);

        assertThat(created.getId()).isEqualTo(3);
        assertThat(created.getName()).isEqualTo("bob");
        assertThat(created.getRole()).isEqualTo(UserRole.ADMIN);
        assertThat(created.isEnabled()).isTrue();
        assertThat(created.getCreatedAt()).isNotNull();
        assertThat(gateway.userService.get(3)).usingRecursiveComparison().isEqualTo(created);
        assertThat(gateway.userService.list()).extracting(UserResult::getName)
                .containsExactly("admin", "alice", "bob");
        assertThat(gateway.audit.notes()).containsExactly("用户 bob,ADMIN");
    }

    @Test
    void rejectsDuplicateNames() {
        assertRejected(() -> gateway.userService.create("alice", UserRole.ADMIN), Type.CONFLICT, ErrorCode.CONFLICT)
                .withMessage("用户名已存在:alice");

        assertThat(gateway.userService.list()).extracting(user -> user.getName() + " " + user.getRole())
                .containsExactly("admin ADMIN", "alice USER");
    }

    @Test
    void unknownUsersAreNotFound() {
        assertRejected(() -> gateway.userService.get(99), Type.NOT_FOUND, ErrorCode.NOT_FOUND)
                .withMessage("用户不存在:99");
        assertRejected(() -> gateway.userService.update(99, UserRole.USER, true), Type.NOT_FOUND,
                ErrorCode.NOT_FOUND);
        assertRejected(() -> gateway.userService.delete(99), Type.NOT_FOUND, ErrorCode.NOT_FOUND);
        assertThat(gateway.audit.notes()).isEmpty();
    }

    /**
     * 先查询再插入挡不住同时提交的请求:这里让 8 个请求都查到没有重名之后才插入。
     * 仓储按唯一约束只接受一个,其余的也要按重名拒绝,不能变成别的错误。
     */
    @Test
    void onlyOneConcurrentRequestCreatesTheUser() throws Exception {
        int requests = 8;
        CyclicBarrier allLookedUp = new CyclicBarrier(requests);
        UserServiceApplication service = new UserServiceApplication(
                afterEachLookup(gateway.users, () -> allLookedUp.await(10, TimeUnit.SECONDS)), gateway.audit);
        List<Callable<String>> tasks = IntStream.range(0, requests).<Callable<String>>mapToObj(i -> () -> {
            try {
                return "created " + service.create("carol", UserRole.USER).getName();
            } catch (DomainException e) {
                return e.getType() + " " + e.getMessage();
            }
        }).toList();

        List<String> results;
        try (var pool = Executors.newFixedThreadPool(requests)) {
            results = pool.invokeAll(tasks).stream().map(Future::resultNow).sorted().toList();
        }

        String conflict = "CONFLICT 用户名已存在:carol";
        assertThat(results).containsExactly(conflict, conflict, conflict, conflict, conflict, conflict, conflict,
                "created carol");
        assertThat(gateway.database.users.where(user -> user.name.equals("carol"))).hasSize(1);
    }

    @Test
    void disablingUserRevokesKeysButKeepsSites() {
        createSiteOfAlice();
        String delivered = gateway.proxy.loadedText();
        int loads = gateway.proxy.loads();

        UserResult disabled = gateway.userService.update(alice.getUserId(), UserRole.USER, false);

        assertThat(disabled.isEnabled()).isFalse();
        assertThat(signIn(aliceKey)).isEmpty();
        assertThat(gateway.audit.notes()).containsExactly("用户 alice,USER,已停用");
        gateway.reconcile();
        assertThat(gateway.proxy.loads()).as("停用用户不重新下发,自动修复也认为配置没有变").isEqualTo(loads);
        assertThat(gateway.proxy.loadedText()).isEqualTo(delivered);
        assertThat(hasSiteDomain("a.example.com").test(gateway.configuration())).as("站点继续运行").isTrue();
        assertThat(gateway.siteService.get(1).getOwner()).isEqualTo("alice");

        UserResult enabled = gateway.userService.update(alice.getUserId(), UserRole.USER, true);

        assertThat(enabled.isEnabled()).isTrue();
        assertThat(signIn(aliceKey)).as("重新启用后,原来的密钥继续有效").get()
                .satisfies(caller -> assertThat(caller.getName()).isEqualTo("alice"));
        assertThat(gateway.audit.last()).isEqualTo("用户 alice,USER");
    }

    @Test
    void roleChangesApplyImmediately() {
        assertThat(signIn(aliceKey).orElseThrow().isAdmin()).isFalse();

        UserResult promoted = gateway.userService.update(alice.getUserId(), UserRole.ADMIN, true);

        assertThat(promoted.getRole()).isEqualTo(UserRole.ADMIN);
        assertThat(signIn(aliceKey).orElseThrow().isAdmin()).as("不用换密钥,下一次请求就是管理员").isTrue();
        assertThat(gateway.audit.notes()).containsExactly("用户 alice,ADMIN");

        gateway.userService.update(alice.getUserId(), UserRole.USER, true);

        assertThat(signIn(aliceKey).orElseThrow().isAdmin()).isFalse();
    }

    @Test
    void builtInAdminCannotBeLockedOut() {
        assertRejected(() -> gateway.userService.update(1, UserRole.USER, true), Type.CONFLICT, ErrorCode.CONFLICT)
                .withMessage("内置管理员不能停用或降级");
        assertRejected(() -> gateway.userService.update(1, UserRole.ADMIN, false), Type.CONFLICT,
                ErrorCode.CONFLICT);
        assertRejected(() -> gateway.userService.delete(1), Type.CONFLICT, ErrorCode.CONFLICT)
                .withMessage("内置管理员不能删除");

        UserRow admin = gateway.database.users.get(1);
        assertThat(admin.role).isEqualTo(UserRole.ADMIN);
        assertThat(admin.enabled).isTrue();
        assertThat(signIn(GatewayFixture.ADMIN_KEY)).get().satisfies(caller -> {
            assertThat(caller.getUserId()).isEqualTo(1);
            assertThat(caller.isAdmin()).isTrue();
        });
        assertThat(gateway.userService.update(1, UserRole.ADMIN, true).getName()).as("没有降级也没有停用的修改可以保存")
                .isEqualTo("admin");
    }

    @Test
    void deletesOnlyUsersWithoutSites() {
        createSiteOfAlice();

        assertRejected(() -> gateway.userService.delete(alice.getUserId()), Type.CONFLICT, ErrorCode.CONFLICT);

        assertThat(signIn(aliceKey)).as("没有删除,密钥仍然有效").isPresent();
        assertThat(gateway.siteService.get(1).getOwner()).isEqualTo("alice");

        gateway.siteService.delete(1);
        gateway.audit.clear();
        gateway.userService.delete(alice.getUserId());

        assertThat(signIn(aliceKey)).as("密钥随用户一起删除").isEmpty();
        assertThat(gateway.database.apiKeys.size()).isZero();
        assertThat(gateway.userService.list()).extracting(UserResult::getName).containsExactly("admin");
        assertThat(gateway.audit.notes()).containsExactly("用户 alice");
    }
}
