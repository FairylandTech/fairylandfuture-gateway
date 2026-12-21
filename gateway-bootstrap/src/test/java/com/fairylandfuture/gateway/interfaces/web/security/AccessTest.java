package com.fairylandfuture.gateway.interfaces.web.security;

import com.fairylandfuture.gateway.IntegrationTest;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

class AccessTest extends IntegrationTest {

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    RequestMappingHandlerMapping mappings;
    @Autowired
    DataSource dataSource;

    private long aliceId;
    private String alice;
    private String bob;

    private static String message(MvcTestResult result) {
        return JsonPath.read(text(result), "$.message");
    }

    // ---------- 站点权限 ----------

    private static String text(MvcTestResult result) {
        return new String(result.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8);
    }

    @BeforeEach
    void createUsers() {
        createUpstream("web", "web:80");
        aliceId = createUser("alice", "USER");
        alice = createKey(aliceId);
        bob = createKey(createUser("bob", "USER"));
    }

    @Test
    void usersOnlySeeTheirOwnSites() {
        assertThat(callAs(alice, HttpMethod.POST, "/api/v1/sites", site("alice.example.com", "/", "web")))
                .hasStatus(201).bodyJson().isLenientlyEqualTo("{\"data\":{\"id\":1,\"owner\":\"alice\"}}");
        callAs(bob, HttpMethod.POST, "/api/v1/sites", site("bob.example.com", "/", "web"));
        createSite("admin.example.com", "/", "web");

        assertThat(get(alice, "/sites")).bodyText().contains("alice.example.com")
                .doesNotContain("bob.example.com", "admin.example.com");
        assertThat(get(KEY, "/sites")).bodyText()
                .contains("alice.example.com", "bob.example.com", "admin.example.com");
        assertThat(get(alice, "/sites/1")).hasStatusOk();
        // 他人的站点和不存在的站点,除编号外没有区别
        assertThat(message(get(bob, "/sites/1")).replace('1', '9')).isEqualTo(message(get(bob, "/sites/9")));
    }

    /**
     * 普通用户的列表只读取自己的站点,内容要与逐个查看的完全相同。
     */
    @Test
    void usersListTheSameContentAsDetails() {
        callAs(bob, HttpMethod.POST, "/api/v1/sites", site("bob.example.com", "/", "web"));
        assertThat(callAs(alice, HttpMethod.POST, "/api/v1/sites", """
                {"name":"完整","domains":["a2.example.com","a1.example.com"],"externalRef":"order-1",
                 "ipAllow":["203.0.113.0/24"],"ipDeny":["203.0.113.9"],
                 "rules":[{"path":"/","type":"STATIC","spaFallback":true},
                          {"path":"/api/","type":"PROXY","upstream":"web","requireKey":true,"readTimeout":90,
                           "rateLimit":{"second":10,"minute":100}}]}""")).hasStatus(201);
        callAs(alice, HttpMethod.POST, "/api/v1/sites", site("a3.example.com", "/", "web"));

        List<Object> list = JsonPath.read(text(get(alice, "/sites")), "$.data");
        assertThat(list).containsExactly(JsonPath.read(text(get(alice, "/sites/2")), "$.data"),
                JsonPath.read(text(get(alice, "/sites/3")), "$.data"));
        assertThat(JsonPath.<List<Object>>read(text(get(alice, "/sites?externalRef=order-1")), "$.data[*].id"))
                .containsExactly(2);
        assertThat(JsonPath.<List<Object>>read(text(get(bob, "/sites?externalRef=order-1")), "$.data")).isEmpty();
    }

    /**
     * 总览和跨站点的证书列表不带站点编号,由应用层按所有者过滤。
     */
    @Test
    void usersOnlySeeTheirOwnCertificatesAndCounts() {
        callAs(alice, HttpMethod.POST, "/api/v1/sites", site("alice.example.com", "/", "web"));
        callAs(bob, HttpMethod.POST, "/api/v1/sites", site("bob.example.com", "/", "web"));
        createSite("admin.example.com", "/", "web");

        assertThat(get(alice, "/overview")).hasStatusOk().bodyJson().isLenientlyEqualTo(
                "{\"data\":{\"sites\":1,\"domains\":1,\"upstreams\":1,\"certificates\":{\"pending\":1}}}");
        assertThat(get(KEY, "/overview")).hasStatusOk().bodyJson().isLenientlyEqualTo(
                "{\"data\":{\"sites\":3,\"domains\":3,\"upstreams\":1,\"certificates\":{\"pending\":3}}}");

        for (String query : List.of("", "?q=example", "?q=bob", "?state=PENDING", "?attention=false&limit=500")) {
            assertThat(get(alice, "/certificates" + query)).as(query).hasStatusOk().bodyText()
                    .doesNotContain("bob", "admin.example.com");
        }
        assertThat(get(alice, "/certificates")).bodyText().contains("alice.example.com", "\"owner\":\"alice\"");
        assertThat(get(alice, "/certificates?q=bob")).bodyJson().isLenientlyEqualTo("{\"data\":[]}");
        assertThat(get(KEY, "/certificates")).bodyText()
                .contains("alice.example.com", "bob.example.com", "admin.example.com", "\"owner\":\"bob\"");
    }

    /**
     * 普通用户搜不到别人的站点和域名,也没有用户这一类。后端所有人都能查看。
     */
    @Test
    void usersOnlySearchTheirOwnSites() {
        callAs(alice, HttpMethod.POST, "/api/v1/sites", site("alice.example.com", "/", "web"));
        callAs(bob, HttpMethod.POST, "/api/v1/sites", site("bob.example.com", "/", "web"));
        createSite("admin.example.com", "/", "web");

        for (String q : List.of("example", "bob", "admin", "alice", "web")) {
            assertThat(get(alice, "/search?q=" + q)).as(q).hasStatusOk().bodyText()
                    .doesNotContain("bob", "admin.example.com", "\"owner\":\"admin\"");
        }
        assertThat(get(alice, "/search?q=example")).bodyJson().isLenientlyEqualTo("""
                {"data":{"sites":{"hasMore":false,"items":[{"owner":"alice","matchedDomain":"alice.example.com"}]},
                "users":null}}""");
        assertThat(get(alice, "/search?q=web")).bodyJson().isLenientlyEqualTo(
                "{\"data\":{\"upstreams\":{\"items\":[{\"name\":\"web\",\"targets\":[\"web:80\"]}]},\"users\":null}}");
        assertThat(get(alice, "/search?q=bob")).bodyJson().isLenientlyEqualTo(
                "{\"data\":{\"sites\":{\"items\":[]},\"upstreams\":{\"items\":[]},\"users\":null}}");

        assertThat(get(KEY, "/search?q=bob")).bodyJson().isLenientlyEqualTo("""
                {"data":{"sites":{"items":[{"owner":"bob","matchedDomain":"bob.example.com"}]},
                "users":{"items":[{"name":"bob"}]}}}""");
        assertThat(get(KEY, "/search?q=example")).bodyText()
                .contains("alice.example.com", "bob.example.com", "admin.example.com");
    }

    /**
     * 枚举全部接口,以 bob 的身份访问 alice 的站点。
     * 新增接口时这里会失败,提醒确认普通用户能否访问。
     */
    @Test
    void everyEndpointIsProtected() {
        callAs(alice, HttpMethod.POST, "/api/v1/sites", site("alice.example.com", "/", "web"));
        Map<String, Integer> actual = new TreeMap<>();
        mappings.getHandlerMethods().keySet().forEach(info -> info.getPatternValues().stream()
                .filter(pattern -> pattern.startsWith("/api/"))
                .forEach(pattern -> info.getMethodsCondition().getMethods().forEach(method -> {
                    String uri = pattern.replace("{siteId}", "1").replace("{keyId}", "1").replaceAll("\\{\\w+}", "1");
                    var request = mvc.method(method.asHttpMethod()).uri(uri).header("Authorization", "Bearer " + bob)
                            .contentType(pattern.endsWith("/releases") ? "application/zip" : "application/json");
                    actual.put(pattern.substring("/api/v1".length()) + " " + method,
                            request.content("{}").exchange().getResponse().getStatus());
                })));

        Map<String, Integer> expected = new TreeMap<>(Map.ofEntries(
                Map.entry("/me GET", 200),
                Map.entry("/overview GET", 200),
                Map.entry("/certificates GET", 200),
                Map.entry("/plugins GET", 200),
                Map.entry("/plugins/{name}/schema GET", 404), // 没有名为 1 的插件,说明已经通过了权限检查
                Map.entry("/global/plugins GET", 403),
                Map.entry("/global/plugins/{name} PUT", 403),
                Map.entry("/global/plugins/{name} DELETE", 403),
                Map.entry("/global/plugins/{name}/preview POST", 403),
                Map.entry("/sites/{siteId}/plugins GET", 404),
                Map.entry("/sites/{siteId}/plugins/{name} PUT", 404),
                Map.entry("/sites/{siteId}/plugins/{name} DELETE", 404),
                Map.entry("/sites/{siteId}/plugins/{name}/preview POST", 404),
                Map.entry("/sites/{siteId}/rules/{ruleId}/plugins GET", 404),
                Map.entry("/sites/{siteId}/rules/{ruleId}/plugins/effective GET", 404),
                Map.entry("/sites/{siteId}/rules/{ruleId}/plugins/{name} PUT", 404),
                Map.entry("/sites/{siteId}/rules/{ruleId}/plugins/{name} DELETE", 404),
                Map.entry("/sites/{siteId}/rules/{ruleId}/plugins/{name}/preview POST", 404),
                Map.entry("/search GET", 400), // 没有带 q,说明已经通过了权限检查
                Map.entry("/sites GET", 200),
                Map.entry("/sites POST", 422),
                Map.entry("/sites/{siteId} GET", 404),
                Map.entry("/sites/{siteId} PUT", 404),
                Map.entry("/sites/{siteId} DELETE", 404),
                Map.entry("/sites/{siteId}/certificates GET", 404),
                Map.entry("/sites/{siteId}/certificates/retry POST", 404),
                Map.entry("/sites/{siteId}/certificates/{domain}/retry POST", 404),
                Map.entry("/sites/{siteId}/domains POST", 404),
                Map.entry("/sites/{siteId}/domains/move POST", 404),
                Map.entry("/sites/{siteId}/domains/{domain} DELETE", 404),
                Map.entry("/sites/{siteId}/keys GET", 404),
                Map.entry("/sites/{siteId}/keys POST", 404),
                Map.entry("/sites/{siteId}/keys/{keyId} DELETE", 404),
                Map.entry("/sites/{siteId}/releases GET", 404),
                Map.entry("/sites/{siteId}/releases POST", 404),
                Map.entry("/sites/{siteId}/releases/{number}/activate POST", 404),
                Map.entry("/upstreams GET", 200),
                Map.entry("/upstreams/{id} GET", 200),
                Map.entry("/upstreams POST", 403),
                Map.entry("/upstreams/{id} PUT", 403),
                Map.entry("/upstreams/{id} DELETE", 403),
                Map.entry("/api-keys GET", 200),
                Map.entry("/api-keys POST", 422),
                Map.entry("/api-keys/{keyId} DELETE", 404), // 编号 1 是 alice 的密钥
                Map.entry("/users GET", 403),
                Map.entry("/users POST", 403),
                Map.entry("/users/{userId} GET", 403),
                Map.entry("/users/{userId} PUT", 403),
                Map.entry("/users/{userId} DELETE", 403),
                Map.entry("/users/{userId}/api-keys GET", 403),
                Map.entry("/users/{userId}/api-keys POST", 403),
                Map.entry("/audit-logs GET", 403),
                Map.entry("/system/certificate/retry POST", 403),
                Map.entry("/system/status GET", 403)));
        assertThat(actual).isEqualTo(expected);
        assertThat(get(alice, "/sites/1")).as("站点没有被改动").hasStatusOk();
        assertThat(get(alice, "/me")).as("密钥没有被删除").hasStatusOk();
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/v1/sites/%31", "/api/v1/sites/01", "/api/v1/sites/+1", "/api/v1/sites/1/",
            "/api/v1//sites/1", "/api/v1/me/../users", "/api/v1/sites/1;a=b", "/api/v1/upstreams/../users",
            "/api/v1/%75sers", "/API/v1/users"})
    void unusualPathsDoNotBypassChecks(String uri) {
        callAs(alice, HttpMethod.POST, "/api/v1/sites", site("alice.example.com", "/", "web"));
        MvcTestResult result = mvc.get().uri(java.net.URI.create(uri)).header("Authorization", "Bearer " + bob).exchange();
        assertThat(result.getResponse().getStatus()).isBetween(400, 499);
        assertThat(text(result)).doesNotContain("alice");
    }

    // ---------- 用户和密钥 ----------

    @Test
    void ownersManageTheirSites() {
        callAs(alice, HttpMethod.POST, "/api/v1/sites", site("a.example.com", "/", "web"));
        assertThat(callAs(alice, HttpMethod.PUT, "/api/v1/sites/1", site("b.example.com", "/", "web"))).hasStatusOk()
                .bodyJson().isLenientlyEqualTo("{\"data\":{\"owner\":\"alice\"}}");
        assertThat(callAs(bob, HttpMethod.POST, "/api/v1/sites", site("b.example.com", "/", "web"))).hasStatus(409);
        assertThat(callAs(alice, HttpMethod.DELETE, "/api/v1/sites/1", null)).hasStatus(204);
    }

    @Test
    void onlyAdminsTransferSites() {
        callAs(alice, HttpMethod.POST, "/api/v1/sites", site("a.example.com", "/", "web"));
        String toBob = site("a.example.com", "/", "web").replaceFirst("\\{", "{\"owner\":\"bob\",");
        assertThat(callAs(alice, HttpMethod.PUT, "/api/v1/sites/1", toBob)).hasStatus(403);
        assertThat(callAs(alice, HttpMethod.POST, "/api/v1/sites", toBob.replace("a.example", "c.example"))).hasStatus(403);
        assertThat(callAs(alice, HttpMethod.PUT, "/api/v1/sites/1", toBob.replace("bob", "alice"))).hasStatusOk();

        // 管理员修改时不指定 owner,归属不变
        assertThat(call(HttpMethod.PUT, "/api/v1/sites/1", site("a.example.com", "/", "web")))
                .bodyJson().isLenientlyEqualTo("{\"data\":{\"owner\":\"alice\"}}");
        assertThat(call(HttpMethod.PUT, "/api/v1/sites/1", toBob)).hasStatusOk();
        assertThat(get(alice, "/sites/1")).hasStatus(404);
        assertThat(get(bob, "/sites/1")).hasStatusOk();
        assertThat(call(HttpMethod.PUT, "/api/v1/sites/1", toBob.replace("bob", "nobody"))).hasStatus(422);
    }

    @Test
    void disablingUserRevokesKeysButKeepsSites() {
        callAs(alice, HttpMethod.POST, "/api/v1/sites", site("a.example.com", "/", "web"));
        assertThat(updateUser(aliceId, "USER", false)).hasStatusOk();
        assertThat(get(alice, "/me")).hasStatus(401);
        assertThat(kong.config).contains("a.example.com");
        updateUser(aliceId, "USER", true);
        assertThat(get(alice, "/me")).hasStatusOk();
    }

    @Test
    void roleChangesApplyImmediately() {
        assertThat(get(alice, "/users")).hasStatus(403);
        updateUser(aliceId, "ADMIN", true);
        assertThat(get(alice, "/users")).hasStatusOk();
        updateUser(aliceId, "USER", true);
        assertThat(get(alice, "/users")).hasStatus(403);
    }

    @Test
    void builtInAdminCannotBeLockedOut() {
        assertThat(get(KEY, "/me")).bodyJson()
                .isLenientlyEqualTo("{\"data\":{\"id\":1,\"name\":\"admin\",\"role\":\"ADMIN\"}}");
        assertThat(updateUser(1, "USER", true)).hasStatus(409);
        assertThat(updateUser(1, "ADMIN", false)).hasStatus(409);
        assertThat(get(KEY, "/users")).hasStatusOk();
    }

    @Test
    void deletesOnlyUsersWithoutSites() {
        callAs(alice, HttpMethod.POST, "/api/v1/sites", site("a.example.com", "/", "web"));
        assertThat(call(HttpMethod.DELETE, "/api/v1/users/" + aliceId, null)).hasStatus(409);
        assertThat(get(alice, "/me")).hasStatusOk();
        callAs(alice, HttpMethod.DELETE, "/api/v1/sites/1", null);
        assertThat(call(HttpMethod.DELETE, "/api/v1/users/" + aliceId, null)).hasStatus(204);
        assertThat(get(alice, "/me")).hasStatus(401);
        assertThat(call(HttpMethod.DELETE, "/api/v1/users/1", null)).hasStatus(409);
    }

    @Test
    void validatesUsers() {
        assertThat(call(HttpMethod.POST, "/api/v1/users", "{\"name\":\"alice\",\"role\":\"USER\"}")).hasStatus(409);
        assertThat(call(HttpMethod.POST, "/api/v1/users", "{\"name\":\"A b\",\"role\":\"USER\"}")).hasStatus(422);
        assertThat(call(HttpMethod.POST, "/api/v1/users", "{\"name\":\"x\",\"role\":\"ROOT\"}")).hasStatus(400);
        assertThat(get(KEY, "/users/99")).hasStatus(404);
    }

    /**
     * 先查询再插入挡不住同时提交的请求,由唯一约束保证只创建一个,其余的也要返回 409 而不是 500。
     */
    @Test
    void onlyOneConcurrentRequestCreatesTheUser() throws Exception {
        List<Future<Integer>> results;
        try (var pool = Executors.newFixedThreadPool(8)) {
            try (Connection lock = dataSource.getConnection(); Statement statement = lock.createStatement()) {
                // 挡住插入、不挡查询:8 个请求都查到没有重名,再一起插入
                lock.setAutoCommit(false);
                statement.execute("lock table users in share mode");
                results = IntStream.range(0, 8).mapToObj(i -> pool.submit(() -> call(HttpMethod.POST, "/api/v1/users",
                        "{\"name\":\"carol\",\"role\":\"USER\"}").getResponse().getStatus())).toList();
                awaitBlockedInserts(8);
                lock.commit();
            }
        }
        assertThat(results.stream().map(Future::resultNow).sorted())
                .containsExactly(201, 409, 409, 409, 409, 409, 409, 409);
        assertThat(jdbc.sql("select count(*) from users where name = 'carol'").query(Integer.class).single())
                .isEqualTo(1);
    }

    private void awaitBlockedInserts(int count) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (jdbc.sql("""
                        select count(*) from pg_stat_activity
                        where wait_event_type = 'Lock' and query ilike 'insert into users%'""")
                .query(Integer.class).single() < count) {
            assertThat(System.nanoTime() - deadline).as("请求没有都等在插入上").isNegative();
            Thread.sleep(10);
        }
    }

    @Test
    void storesOnlyHashOfKeys() {
        assertThat(alice).startsWith("gwk_").hasSize(47);
        String stored = jdbc.sql("select api_keys::text from api_keys where user_id = ?").param(aliceId)
                .query(String.class).single();
        assertThat(stored).doesNotContain(alice).contains(alice.substring(0, 10));
        assertThat(get(alice, "/api-keys")).bodyText().contains(alice.substring(0, 10)).doesNotContain(alice);
    }

    // ---------- 操作日志 ----------

    @Test
    void usersManageTheirOwnKeys() {
        MvcTestResult created = callAs(alice, HttpMethod.POST, "/api/v1/api-keys", "{\"name\":\"ci\"}");
        String second = JsonPath.read(text(created), "$.data.key");
        int id = JsonPath.read(text(created), "$.data.id");
        assertThat(get(second, "/me")).bodyText().contains("alice");
        assertThat(get(second, "/api-keys")).bodyText().contains("\"lastUsedAt\":\"20");

        assertThat(callAs(bob, HttpMethod.DELETE, "/api/v1/api-keys/" + id, null)).hasStatus(404);
        assertThat(callAs(alice, HttpMethod.DELETE, "/api/v1/api-keys/" + id, null)).hasStatus(204);
        assertThat(get(second, "/me")).hasStatus(401);
        assertThat(get(alice, "/me")).hasStatusOk();
        assertThat(call(HttpMethod.DELETE, "/api/v1/api-keys/1", null)).as("管理员可以删除任何人的").hasStatus(204);
        assertThat(get(alice, "/me")).hasStatus(401);
    }

    @Test
    void keysExpire() {
        Instant expiresAt = Instant.now().plus(Duration.ofDays(1));
        String temporary = JsonPath.read(text(callAs(alice, HttpMethod.POST, "/api/v1/api-keys",
                "{\"name\":\"t\",\"expiresAt\":\"" + expiresAt + "\"}")), "$.data.key");
        assertThat(get(temporary, "/me")).hasStatusOk();

        // 临时密钥不能创建有效期更长的密钥
        assertThat(callAs(temporary, HttpMethod.POST, "/api/v1/api-keys", "{\"name\":\"x\"}")).hasStatus(422);
        assertThat(callAs(temporary, HttpMethod.POST, "/api/v1/api-keys",
                "{\"name\":\"x\",\"expiresAt\":\"" + expiresAt.plusSeconds(60) + "\"}")).hasStatus(422);
        assertThat(callAs(temporary, HttpMethod.POST, "/api/v1/api-keys",
                "{\"name\":\"x\",\"expiresAt\":\"" + expiresAt.minusSeconds(60) + "\"}")).hasStatus(201);
        assertThat(callAs(alice, HttpMethod.POST, "/api/v1/api-keys",
                "{\"name\":\"x\",\"expiresAt\":\"2020-01-01T00:00:00Z\"}")).hasStatus(422);

        jdbc.sql("update api_keys set expires_at = now() - interval '1 second' where name = 't'").update();
        assertThat(get(temporary, "/me")).hasStatus(401);
    }

    // ---------- 工具方法 ----------

    @Test
    void recordsChangesIncludingRejectedOnes() {
        jdbc.sql("truncate audit_logs").update();
        callAs(alice, HttpMethod.POST, "/api/v1/sites", site("a.example.com", "/", "web"));
        callAs(bob, HttpMethod.DELETE, "/api/v1/sites/1", null);
        callAs(alice, HttpMethod.DELETE, "/api/v1/sites/1", null);
        get(alice, "/sites");

        assertThat(get(KEY, "/audit-logs")).bodyJson().isLenientlyEqualTo("""
                {"data":[{"user":"alice","method":"DELETE","path":"/api/v1/sites/1","status":204,
                  "detail":"站点 测试站点(a.example.com),所有者 alice"},
                 {"user":"bob","method":"DELETE","status":404,"detail":null},
                 {"user":"alice","method":"POST","path":"/api/v1/sites","status":201}]}""");
        int newest = JsonPath.read(text(get(KEY, "/audit-logs?limit=1")), "$.data[0].id");
        assertThat(get(KEY, "/audit-logs?limit=1&before=" + newest)).bodyText().contains("bob").doesNotContain("alice");
    }

    @Test
    void neverLogsKeys() {
        callAs(alice, HttpMethod.POST, "/api/v1/api-keys", "{\"name\":\"ci\"}");
        assertThat(get(KEY, "/audit-logs")).bodyText().contains("API Key ci(gwk_").doesNotContain(alice);
        int longest = jdbc.sql("select max(length(detail)) from audit_logs where detail like 'API Key%'")
                .query(Integer.class).single();
        assertThat(longest).isLessThan(47);
    }

    private long createUser(String name, String role) {
        MvcTestResult result = call(HttpMethod.POST, "/api/v1/users",
                "{\"name\":\"%s\",\"role\":\"%s\"}".formatted(name, role));
        assertThat(result).hasStatus(201);
        return ((Number) JsonPath.read(text(result), "$.data.id")).longValue();
    }

    private String createKey(long userId) {
        return JsonPath.read(text(call(HttpMethod.POST, "/api/v1/users/" + userId + "/api-keys",
                "{\"name\":\"default\"}")), "$.data.key");
    }

    private MvcTestResult updateUser(long id, String role, boolean enabled) {
        return call(HttpMethod.PUT, "/api/v1/users/" + id,
                "{\"role\":\"%s\",\"enabled\":%s}".formatted(role, enabled));
    }

    private MvcTestResult get(String key, String path) {
        return callAs(key, HttpMethod.GET, "/api/v1" + path, null);
    }
}
