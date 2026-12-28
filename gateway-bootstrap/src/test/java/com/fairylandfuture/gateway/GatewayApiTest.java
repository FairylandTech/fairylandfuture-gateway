package com.fairylandfuture.gateway;

import com.fairylandfuture.gateway.FakeKong.Mode;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

class GatewayApiTest extends IntegrationTest {

    // ---------- 正常流程 ----------

    @Test
    void addsReverseProxyDomain() throws IOException {
        assertThat(createUpstream("order-api", "backend:8080")).hasStatus(201)
                .bodyJson().isLenientlyEqualTo("""
                        {"data":{"id":1,"name":"order-api","targets":["backend:8080"]}}""");

        MvcTestResult result = createSite("api.example.com", "/", "order-api");

        assertThat(result).hasStatus(201).bodyJson().isLenientlyEqualTo("""
                {"data":{"id":1,"name":"测试站点","domains":["api.example.com"],"forceHttps":true,
                 "rules":[{"path":"/","type":"PROXY","upstream":"order-api","websocket":false}]}}""");
        assertThat(kong.config).contains("target: backend:8080", "host: up-1", "- api.example.com");
        assertThat(Files.readString(kongYml())).isEqualTo(kong.config);
        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(kongYml()))).isEqualTo("rw-------");
        try (var files = Files.list(configDir)) {
            assertThat(files).as("不留下临时文件").containsExactlyInAnyOrder(kongYml(), sitesDir());
        }
        assertThat(call(HttpMethod.GET, "/api/v1/system/status", null)).bodyJson()
                .isLenientlyEqualTo("{\"data\":{\"kongReachable\":true,\"inSync\":true,\"acme\":{\"enabled\":true}}}");
    }

    @Test
    void updatesSiteAndReleasesOldDomain() {
        createUpstream("a", "a:80");
        createUpstream("b", "b:80");
        createSite("old.example.com", "/", "a");

        assertThat(call(HttpMethod.PUT, "/api/v1/sites/1", site("new.example.com", "/api/", "b"))).hasStatusOk();

        assertThat(kong.config).contains("new.example.com", "/api/", "host: up-2").doesNotContain("old.example.com");
        assertThat(createSite("old.example.com", "/", "a")).hasStatus(201);
    }

    @Test
    void updatingSiteWithSameDomainsIsNotAConflict() {
        createUpstream("a", "a:80");
        createSite("a.example.com", "/", "a");
        assertThat(call(HttpMethod.PUT, "/api/v1/sites/1", site("a.example.com", "/v2/", "a"))).hasStatusOk();
    }

    @Test
    void savesAndClearsReadTimeout() {
        createUpstream("a", "a:80");
        assertThat(call(HttpMethod.POST, "/api/v1/sites", siteWithReadTimeout("\"PROXY\",\"upstream\":\"a\"", 360)))
                .hasStatus(201).bodyJson().isLenientlyEqualTo("{\"data\":{\"rules\":[{\"readTimeout\":360}]}}");
        assertThat(kong.config).contains("retries: 0", "read_timeout: 360000");
        reconcile();
        assertThat(kong.loads).as("从数据库读出的结果一致,不重复下发").isEqualTo(2);

        assertThat(call(HttpMethod.PUT, "/api/v1/sites/1", site("a.example.com", "/", "a"))).hasStatusOk()
                .bodyText().doesNotContain("readTimeout");
        assertThat(kong.config).contains("read_timeout: 60000").doesNotContain("retries");
    }

    @Test
    void rejectsInvalidReadTimeout() {
        createUpstream("a", "a:80");
        for (int seconds : new int[]{-1, 0, 3601}) {
            assertThat(call(HttpMethod.POST, "/api/v1/sites",
                    siteWithReadTimeout("\"PROXY\",\"upstream\":\"a\"", seconds)))
                    .hasStatus(422).bodyText().contains("readTimeout");
        }
        assertThat(call(HttpMethod.POST, "/api/v1/sites", siteWithReadTimeout("\"STATIC\"", 60)))
                .hasStatus(422).bodyText().contains("readTimeout");
        assertThat(count("sites")).isZero();
    }

    private static String siteWithReadTimeout(String type, int seconds) {
        return """
                {"name":"a","domains":["a.example.com"],
                 "rules":[{"path":"/","type":%s,"readTimeout":%d}]}""".formatted(type, seconds);
    }

    @Test
    void deletesSiteThenUpstream() {
        createUpstream("a", "a:80");
        createSite("a.example.com", "/", "a");

        assertThat(call(HttpMethod.DELETE, "/api/v1/upstreams/1", null)).hasStatus(409)
                .bodyText().contains("测试站点");
        assertThat(call(HttpMethod.DELETE, "/api/v1/sites/1", null)).hasStatus(204);
        assertThat(call(HttpMethod.DELETE, "/api/v1/upstreams/1", null)).hasStatus(204);

        assertThat(kong.config).isEqualTo("_format_version: '3.0'\n");
    }

    @Test
    void changingUpstreamTargetsReachesKong() {
        createUpstream("a", "a:80");
        assertThat(call(HttpMethod.PUT, "/api/v1/upstreams/1", upstream("a", "a:81\",\"b:82"))).hasStatusOk();
        assertThat(kong.config).contains("target: a:81", "target: b:82").doesNotContain("a:80");
    }

    @Test
    void storesInternationalDomainAsPunycode() {
        createUpstream("a", "a:80");
        assertThat(createSite("例子.中国", "/", "a")).hasStatus(201).bodyText().contains("xn--fsqu00a.xn--fiqs8s");
    }

    // ---------- Kong 出错时回滚 ----------

    @Test
    void rollsBackWhenKongRejectsConfig() throws IOException {
        createUpstream("a", "a:80");
        String before = kong.config;
        kong.mode = Mode.REJECT;

        assertThat(createSite("a.example.com", "/", "a")).hasStatus(422)
                .bodyText().contains("declarative config is invalid");

        assertThat(count("sites")).isZero();
        assertThat(count("site_domains")).isZero();
        assertThat(Files.readString(kongYml())).isEqualTo(before);
    }

    @Test
    void rollsBackWhenKongFails() {
        kong.mode = Mode.ERROR;
        assertThat(createUpstream("a", "a:80")).hasStatus(503);
        assertThat(count("upstreams")).isZero();
    }

    @Test
    void reconcileUndoesConfigThatLoadedDespiteTheError() {
        createUpstream("a", "a:80");
        String before = kong.config;
        kong.mode = Mode.ERROR_AFTER_LOADING;
        assertThat(createSite("a.example.com", "/", "a")).hasStatus(503);
        assertThat(kong.config).contains("a.example.com");

        kong.mode = Mode.ACCEPT;
        reconcile();

        assertThat(kong.config).isEqualTo(before);
    }

    // ---------- 自动修复 ----------

    @Test
    void reconcileRestoresKongAndFile() throws IOException {
        createUpstream("a", "a:80");
        String expected = kong.config;
        kong.config = "";
        Files.delete(kongYml());

        reconcile();

        assertThat(kong.config).isEqualTo(expected);
        assertThat(Files.readString(kongYml())).isEqualTo(expected);
    }

    @Test
    void reconcileDoesNothingWhenInSync() {
        createUpstream("a", "a:80");
        kong.loads = 0;
        reconcile();
        assertThat(kong.loads).isZero();
    }

    @Test
    void emptyGatewayIsInSync() throws IOException {
        reconcile();

        assertThat(kong.loads).as("Kong 也没有任何配置,不用下发").isZero();
        assertThat(Files.readString(kongYml())).isEqualTo("_format_version: '3.0'\n");
        assertThat(call(HttpMethod.GET, "/api/v1/system/status", null)).bodyJson()
                .isLenientlyEqualTo("{\"data\":{\"inSync\":true}}");
    }

    @Test
    void reconcileClearsKongWhenDatabaseIsEmpty() {
        kong.config = "_format_version: '3.0'\nupstreams:\n- name: up-1\n";
        reconcile();
        assertThat(kong.config).isEqualTo("_format_version: '3.0'\n");

        reconcile();
        assertThat(kong.loads).as("清空后不重复下发").isEqualTo(1);
    }

    @Test
    void queriesReleaseDatabaseConnections() {
        createUpstream("a", "a:80");
        createSite("a.example.com", "/", "a");
        for (int i = 0; i < 20; i++) { // 连接池只有 10 个连接
            for (String uri : List.of("sites", "sites/1", "upstreams", "upstreams/1", "system/status",
                    "sites/1/certificates", "sites/1/releases")) {
                assertThat(call(HttpMethod.GET, "/api/v1/" + uri, null)).hasStatusOk();
            }
        }
    }

    /**
     * 排队的修改不能占满连接池:查询和用户密钥的登录都要查数据库。
     */
    @Test
    void queriesStayFastWhileChangesWaitForSlowKong() throws Exception {
        String userKey = createUserKey("alice");
        kong.delay = Duration.ofSeconds(3);
        try (var pool = Executors.newFixedThreadPool(12)) {
            List<Future<Integer>> changes = IntStream.range(0, 12).mapToObj(i -> pool.submit(
                    () -> createUpstream("slow-" + i, "slow:80").getResponse().getStatus())).toList();
            awaitKongRequest();
            Thread.sleep(300); // 其余修改都已开始等待

            for (String key : List.of(KEY, userKey)) {
                long start = System.nanoTime();
                assertThat(callAs(key, HttpMethod.GET, "/api/v1/sites", null)).hasStatusOk();
                assertThat(Duration.ofNanos(System.nanoTime() - start)).as("查询不等待排队的修改")
                        .isLessThan(Duration.ofSeconds(1));
            }
            assertThat(kong.loads).as("查询时第一个修改还在等待 Kong").isZero();

            kong.delay = Duration.ZERO;
            assertThat(changes).allSatisfy(change -> assertThat(change.get()).isEqualTo(201));
        }
        assertThat(count("upstreams")).isEqualTo(12);
    }

    private String createUserKey(String name) {
        int id = JsonPath.read(text(call(HttpMethod.POST, "/api/v1/users", """
                {"name":"%s","role":"USER"}""".formatted(name))), "$.data.id");
        return JsonPath.read(text(call(HttpMethod.POST, "/api/v1/users/" + id + "/api-keys", "{\"name\":\"k\"}")),
                "$.data.key");
    }

    private static String text(MvcTestResult result) {
        return new String(result.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8);
    }

    private void awaitKongRequest() throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (kong.requests.get() == 0) {
            assertThat(System.nanoTime() - deadline).as("修改没有到达 Kong").isNegative();
            Thread.sleep(10);
        }
    }

    // ---------- 校验和权限 ----------

    @Test
    void requiresAdminKey() {
        assertThat(mvc.get().uri("/api/v1/sites")).hasStatus(401);
        assertThat(mvc.get().uri("/api/v1/sites").header("Authorization", "Bearer wrong")).hasStatus(401);
        assertThat(mvc.get().uri("/healthz/../api/v1/sites")).hasStatus(401);
        assertThat(mvc.get().uri("/.well-known/acme-challenge/../../api/v1/sites")).hasStatus(401);
        assertThat(mvc.get().uri("/.well-known/acme-challenge/x/../../../api/v1/sites")).hasStatus(401);
        assertThat(mvc.get().uri("/healthz")).hasStatusOk();
        assertThat(mvc.get().uri("/.well-known/acme-challenge/unknown")).hasStatus(404);
    }

    @Test
    void rejectsTakenDomainIgnoringCase() {
        createUpstream("a", "a:80");
        createSite("a.example.com", "/", "a");
        assertThat(createSite("A.Example.com", "/", "a")).hasStatus(409).bodyText().contains("a.example.com");
        assertThat(count("sites")).isEqualTo(1);
    }

    @Test
    void onlyOneConcurrentRequestGetsTheDomain() throws Exception {
        createUpstream("a", "a:80");
        List<Callable<Integer>> tasks = IntStream.range(0, 8).<Callable<Integer>>mapToObj(
                i -> () -> createSite("race.example.com", "/", "a").getResponse().getStatus()).toList();
        try (var pool = Executors.newFixedThreadPool(8)) {
            List<Integer> statuses = pool.invokeAll(tasks).stream().map(Future::resultNow).sorted().toList();
            assertThat(statuses).containsExactly(201, 409, 409, 409, 409, 409, 409, 409);
        }
        assertThat(count("sites")).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"localhost", "*.example.com", "a..com", "-a.com", "1.2.3.4", "a b.com", "a_b.com",
            "a.com/x", "a.com:80", "a.com."})
    void rejectsInvalidDomain(String domain) {
        createUpstream("a", "a:80");
        assertThat(createSite(domain, "/", "a")).hasStatus(422);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "api", "~/api", "/a//b", "/../x", "/a/./b", "/a/..", "/a b", "/%2e",
            "/.well-known/acme-challenge/", "/.well-known/acme-challenge-x"})
    void rejectsInvalidPath(String path) {
        createUpstream("a", "a:80");
        assertThat(createSite("a.example.com", path, "a")).hasStatus(422);
    }

    @ParameterizedTest
    @ValueSource(strings = {"localhost:80", "x.localhost:80", "127.0.0.1:80", "127.1:80", "2130706433:80",
            "0x7f000001:80", "0.0.0.0:80", "169.254.169.254:80", "172.30.0.10:8001", "224.0.0.1:80", "300.1.1.1:80",
            "kong:8001", "KONG:8001", "postgres:5432", "fairylandfuture-gateway-kong:8001", "fairylandfuture-gateway-postgres:5432", "backend", "backend:0", "backend:65536", "http://a:80",
            "a..b:80", "[::1]:80"})
    void rejectsForbiddenTarget(String target) {
        assertThat(createUpstream("a", target)).hasStatus(422);
        assertThat(kong.loads).isZero();
    }

    @ParameterizedTest
    @CsvSource({"backend:8080", "my_app-1:3000", "10.0.0.5:80", "192.168.1.20:65535", "172.17.0.1:9000",
            "api.internal.example.com:443"})
    void acceptsTarget(String target) {
        assertThat(createUpstream("a", target)).hasStatus(201);
    }

    @Test
    void reportsRequestMistakes() {
        createUpstream("a", "a:80");
        assertThat(createUpstream("a", "b:80")).hasStatus(409);
        assertThat(createUpstream("Bad Name", "b:80")).hasStatus(422).bodyText().contains("name");
        assertThat(createSite("a.example.com", "/", "missing")).hasStatus(422).bodyText().contains("missing");
        assertThat(call(HttpMethod.POST, "/api/v1/sites", "{}")).hasStatus(422);
        assertThat(call(HttpMethod.POST, "/api/v1/sites", "{bad")).hasStatus(400);
        assertThat(call(HttpMethod.POST, "/api/v1/upstreams", """
                {"name":"b","targets":["b:80"],"typo":1}""")).hasStatus(400);
        assertThat(call(HttpMethod.GET, "/api/v1/sites/99", null)).hasStatus(404);
        assertThat(call(HttpMethod.PUT, "/api/v1/upstreams/99", upstream("x", "x:80"))).hasStatus(404);
    }
}
