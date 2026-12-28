package com.fairylandfuture.gateway.infrastructure.persistence.repository;

import com.fairylandfuture.gateway.common.enums.UserRole;
import com.fairylandfuture.gateway.common.exception.DomainException;
import com.fairylandfuture.gateway.domain.model.site.SiteDomain;
import com.fairylandfuture.gateway.domain.model.user.UserDomain;
import com.fairylandfuture.gateway.domain.model.user.valueobject.ApiKeySecret;
import com.fairylandfuture.gateway.infrastructure.InfrastructureTest;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

/**
 * 用户的存取。内置管理员不能停用、降级和删除是领域层的规则,不在这里。
 */
class UserRepositoryTest extends InfrastructureTest {

    private static void assertConflict(Throwable thrown, String message) {
        assertThat(thrown).isInstanceOfSatisfying(DomainException.class,
                e -> assertThat(e.getType()).isEqualTo(DomainException.Type.CONFLICT)).hasMessage(message);
    }

    /**
     * 内置密钥对应的就是这个用户,它由 schema.sql 创建。
     */
    @Test
    void builtInAdminComesWithTheSchema() {
        assertThat(users.findAll()).extracting(UserDomain::getId, UserDomain::getName, UserDomain::getRole,
                UserDomain::isEnabled).containsExactly(tuple(ADMIN, "admin", UserRole.ADMIN, true));
        assertThat(users.findById(ADMIN)).isPresent();
    }

    @Test
    void storesAndFindsUsers() {
        long alice = user("alice");
        long bob = user("bob", UserRole.ADMIN);

        assertThat(users.findById(alice)).get().satisfies(user -> {
            assertThat(user.getName()).isEqualTo("alice");
            assertThat(user.getRole()).isEqualTo(UserRole.USER);
            assertThat(user.isEnabled()).isTrue();
            assertThat(user.getCreatedAt()).isNotNull();
            assertThat(user.getUpdatedAt()).isNotNull();
        });
        assertThat(users.findByName("bob")).get()
                .extracting(UserDomain::getId, UserDomain::getRole, UserDomain::isEnabled)
                .containsExactly(bob, UserRole.ADMIN, true);
        assertThat(users.findAll()).as("按编号排序").extracting(UserDomain::getName)
                .containsExactly("admin", "alice", "bob");
        assertThat(users.findById(bob + 1)).isEmpty();
        assertThat(users.findByName("nobody")).isEmpty();
    }

    @Test
    void updatesRoleAndEnabled() {
        long alice = user("alice");
        long bob = user("bob");

        modify(alice, UserRole.ADMIN, false);

        assertThat(users.findById(alice)).get()
                .extracting(UserDomain::getName, UserDomain::getRole, UserDomain::isEnabled)
                .containsExactly("alice", UserRole.ADMIN, false);
        assertThat(users.findById(bob)).as("别的用户不变").get()
                .extracting(UserDomain::getRole, UserDomain::isEnabled).containsExactly(UserRole.USER, true);

        modify(alice, UserRole.USER, true);
        assertThat(users.findById(alice)).get().extracting(UserDomain::getRole, UserDomain::isEnabled)
                .containsExactly(UserRole.USER, true);
    }

    @Test
    void rejectsDuplicateNameAsConflict() {
        user("alice");

        assertThatThrownBy(() -> user("alice", UserRole.ADMIN))
                .satisfies(thrown -> assertConflict(thrown, "用户名已存在:alice"));

        assertThat(users.findAll()).extracting(UserDomain::getName, UserDomain::getRole)
                .containsExactly(tuple("admin", UserRole.ADMIN), tuple("alice", UserRole.USER));
    }

    /**
     * 应用层先查询再插入,挡不住同时提交的请求。由唯一约束保证只创建一个,其余的要是冲突,而不是数据库的异常。
     */
    @Test
    void onlyOneConcurrentInsertCreatesTheUser() throws Exception {
        List<Future<Long>> results;
        try (var pool = Executors.newFixedThreadPool(8)) {
            try (Connection lock = dataSource.getConnection(); Statement statement = lock.createStatement()) {
                // 挡住插入,等 8 个都到了再放开:它们互相看不到对方还没提交的记录
                lock.setAutoCommit(false);
                statement.execute("lock table users in share mode");
                results = IntStream.range(0, 8).mapToObj(i -> pool.submit(() -> user("carol"))).toList();
                awaitBlockedInserts(8);
                lock.commit();
            }
        }

        List<Future<Long>> created = results.stream().filter(result -> result.state() == Future.State.SUCCESS).toList();
        assertThat(created).hasSize(1);
        assertThat(results).filteredOn(result -> result.state() != Future.State.SUCCESS).hasSize(7)
                .allSatisfy(result -> assertConflict(result.exceptionNow(), "用户名已存在:carol"));
        assertThat(users.findByName("carol")).get().extracting(UserDomain::getId)
                .isEqualTo(created.getFirst().resultNow());
        assertThat(jdbc.sql("select count(*) from users where name = 'carol'").query(Integer.class).single())
                .isEqualTo(1);
    }

    /**
     * 站点的所有者由外键保证存在,所以名下还有站点的用户删不掉。
     */
    @Test
    void removesOnlyUsersWithoutSites() {
        long alice = user("alice");
        long site = site("alice 的", alice, List.of("a.example.com"), proxy("/", upstream("web", "web:80")));
        ApiKeySecret key = apiKey(alice, "default", null);
        UserDomain user = users.findById(alice).orElseThrow();

        assertThatThrownBy(() -> users.remove(user))
                .satisfies(thrown -> assertConflict(thrown, "用户名下还有站点,请先转交或删除:alice"));
        assertThat(users.findById(alice)).isPresent();
        assertThat(sites.findById(site)).isPresent();
        assertThat(apiKeys.findValid(key)).as("没删掉用户,密钥也还在").isPresent();

        sites.remove(site);
        users.remove(user);
        assertThat(users.findById(alice)).isEmpty();
        assertThat(users.findAll()).extracting(UserDomain::getName).containsExactly("admin");
    }

    @Test
    void removingUserRemovesTheirKeys() {
        long alice = user("alice");
        long bob = user("bob");
        ApiKeySecret first = apiKey(alice, "first", null);
        ApiKeySecret second = apiKey(alice, "second", null);
        ApiKeySecret other = apiKey(bob, "default", null);

        users.remove(users.findById(alice).orElseThrow());

        assertThat(apiKeys.findValid(first)).isEmpty();
        assertThat(apiKeys.findValid(second)).isEmpty();
        assertThat(apiKeys.findAll(alice)).isEmpty();
        assertThat(apiKeys.findValid(other)).as("别人的密钥不受影响").isPresent();
        assertThat(count("api_keys")).isOne();
    }

    /**
     * 停用只让密钥失效,站点继续运行:读取站点和生成配置的查询都不看所有者是否停用。
     */
    @Test
    void disablingUserKeepsTheirSites() {
        long alice = user("alice");
        long site = site("alice 的", alice, List.of("a.example.com"), proxy("/", upstream("web", "web:80")));

        modify(alice, UserRole.USER, false);

        assertThat(users.findById(alice)).get().extracting(UserDomain::isEnabled).isEqualTo(false);
        assertThat(sites.findAll()).extracting(SiteDomain::getId, SiteDomain::getOwnerName)
                .containsExactly(tuple(site, "alice"));
        assertThat(sites.findByOwner(alice)).hasSize(1);
        assertThat(sites.findById(site)).isPresent();
        assertThat(kongConfig()).contains("a.example.com");
    }

    private void modify(long id, UserRole role, boolean enabled) {
        UserDomain user = users.findById(id).orElseThrow();
        user.modify(role, enabled);
        users.update(user);
    }

    private void awaitBlockedInserts(int count) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (jdbc.sql("""
                        select count(*) from pg_stat_activity
                        where wait_event_type = 'Lock' and query ilike 'insert into users%'""")
                .query(Integer.class).single() < count) {
            assertThat(System.nanoTime() - deadline).as("插入没有都等在锁上").isNegative();
            Thread.sleep(10);
        }
    }
}
