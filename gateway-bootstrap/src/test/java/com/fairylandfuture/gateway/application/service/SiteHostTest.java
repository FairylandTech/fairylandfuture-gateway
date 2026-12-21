package com.fairylandfuture.gateway.application.service;

import com.fairylandfuture.gateway.FakeKong.Mode;
import com.fairylandfuture.gateway.IntegrationTest;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 单独增加、移除和移动域名,以及外部标识。都用普通用户的密钥调用。
 */
class SiteHostTest extends IntegrationTest {

    private String alice;
    private String bob;

    @Autowired
    CertificateIssuer worker;

    private static String text(MvcTestResult result) {
        return new String(result.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8);
    }

    private static String staticSite(String extra, String... domains) {
        return """
                {"name":"站点","domains":[%s],"rules":[{"path":"/aaaa","type":"STATIC"}]%s}"""
                .formatted(quoted(List.of(domains)), extra);
    }

    private static String quoted(List<String> domains) {
        return domains.stream().map(domain -> '"' + domain + '"').collect(Collectors.joining(","));
    }

    private static List<String> many(String prefix, int count) {
        return IntStream.range(0, count).mapToObj(i -> prefix + i + ".example.com").toList();
    }

    @BeforeEach
    void createUsers() {
        alice = createUser("alice");
        bob = createUser("bob");
        assertThat(callAs(alice, HttpMethod.POST, "/api/v1/sites", staticSite("", "a.example.com"))).hasStatus(201);
    }

    private String createUser(String name) {
        int id = JsonPath.read(text(call(HttpMethod.POST, "/api/v1/users",
                "{\"name\":\"" + name + "\",\"role\":\"USER\"}")), "$.data.id");
        return JsonPath.read(text(call(HttpMethod.POST, "/api/v1/users/" + id + "/api-keys", "{\"name\":\"k\"}")),
                "$.data.key");
    }

    private MvcTestResult add(String key, long siteId, List<String> domains) {
        return callAs(key, HttpMethod.POST, "/api/v1/sites/" + siteId + "/domains", "{\"domains\":[" + quoted(domains) + "]}");
    }

    private MvcTestResult remove(String key, long siteId, String domain) {
        return callAs(key, HttpMethod.DELETE, "/api/v1/sites/" + siteId + "/domains/" + domain, null);
    }

    private MvcTestResult move(String key, long from, long to, String... domains) {
        return callAs(key, HttpMethod.POST, "/api/v1/sites/" + from + "/domains/move",
                "{\"targetSiteId\":" + to + ",\"domains\":[" + quoted(List.of(domains)) + "]}");
    }

    private List<String> domains(long siteId) {
        return JsonPath.read(text(call(HttpMethod.GET, "/api/v1/sites/" + siteId, null)), "$.data.domains");
    }

    // ---------- 增加 ----------

    @Test
    void addsDomainsAndReportsEachResult() {
        callAs(bob, HttpMethod.POST, "/api/v1/sites", staticSite("", "taken.example.com"));

        MvcTestResult result = add(alice, 1,
                List.of("New.example.com", "a.example.com", "taken.example.com", "bad_name", "new.example.com", "例子.中国", ""));
        assertThat(result).hasStatusOk().bodyJson().isStrictlyEqualTo("""
                {"code":200,"message":"成功","traceId":"%s","data":[
                  {"input":"New.example.com","domain":"new.example.com","status":"added","message":null},
                  {"input":"a.example.com","domain":"a.example.com","status":"exists","message":"域名已在本站点"},
                  {"input":"taken.example.com","domain":"taken.example.com","status":"conflict","message":"域名已被其他站点占用"},
                  {"input":"bad_name","domain":null,"status":"invalid","message":"域名格式不正确:bad_name"},
                  {"input":"new.example.com","domain":"new.example.com","status":"exists","message":"域名已在本站点"},
                  {"input":"例子.中国","domain":"xn--fsqu00a.xn--fiqs8s","status":"added","message":null},
                  {"input":"","domain":null,"status":"invalid","message":"域名格式不正确:"}]}"""
                .formatted(result.getResponse().getHeader("X-Trace-Id")));
        assertThat(text(result)).as("不透露占用者").doesNotContain("bob");
        assertThat(domains(1)).containsExactly("a.example.com", "new.example.com", "xn--fsqu00a.xn--fiqs8s");
        assertThat(kong.config).contains("site-1-r1-new.example.com");
        assertThat(call(HttpMethod.GET, "/api/v1/audit-logs?limit=1", null)).bodyText()
                .contains("站点 站点,添加域名 new.example.com、xn--fsqu00a.xn--fiqs8s");
    }

    @Test
    void repeatingTheSameRequestDoesNotReloadKong() {
        List<String> batch = many("b", 200);
        assertThat(add(alice, 1, batch)).hasStatusOk();
        kong.loads = 0;
        assertThat(add(alice, 1, batch)).hasStatusOk().bodyText().contains("exists").doesNotContain("added");
        assertThat(remove(alice, 1, "missing.example.com")).hasStatus(204);
        assertThat(kong.loads).isZero();
        assertThat(domains(1)).hasSize(201);
    }

    @Test
    void addsNothingWhenLimitIsExceeded() {
        assertThat(add(alice, 1, many("b", 999))).hasStatusOk();
        assertThat(add(alice, 1, List.of("c.example.com"))).hasStatus(422).bodyJson().isLenientlyEqualTo("""
                {"errorCode":"DOMAIN_LIMIT_EXCEEDED","details":{"limit":1000,"count":1001}}""");
        assertThat(add(alice, 1, List.of("b1.example.com"))).as("已有的不计入").hasStatusOk();
        assertThat(domains(1)).hasSize(1000);
        assertThat(callAs(alice, HttpMethod.POST, "/api/v1/sites", staticSite("", many("c", 1001).toArray(String[]::new))))
                .hasStatus(422).bodyText().contains("DOMAIN_LIMIT_EXCEEDED");
        assertThat(callAs(alice, HttpMethod.POST, "/api/v1/sites", staticSite("", many("c", 1000).toArray(String[]::new))))
                .hasStatus(201);
    }

    @Test
    void rollsBackWhenKongFails() {
        kong.mode = Mode.ERROR;
        assertThat(add(alice, 1, List.of("b.example.com"))).hasStatus(503);
        assertThat(remove(alice, 1, "a.example.com")).hasStatus(503);
        assertThat(domains(1)).containsExactly("a.example.com");
    }

    /**
     * 同时增加和移除不同的域名,每个修改都要保留。
     */
    @Test
    void concurrentChangesAreNotLost() throws Exception {
        add(alice, 1, many("old", 8));
        List<Callable<Integer>> tasks = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            String number = String.valueOf(i);
            tasks.add(() -> add(alice, 1, List.of("new" + number + ".example.com", "shared.example.com"))
                    .getResponse().getStatus());
            tasks.add(() -> remove(alice, 1, "old" + number + ".example.com").getResponse().getStatus());
        }
        try (var pool = Executors.newFixedThreadPool(8)) {
            assertThat(pool.invokeAll(tasks).stream().map(Future::resultNow)).containsOnly(200, 204);
        }
        List<String> expected = new ArrayList<>(many("new", 8));
        expected.addAll(List.of("a.example.com", "shared.example.com"));
        assertThat(domains(1)).containsExactlyInAnyOrderElementsOf(expected);
        reconcile();
        assertThat(kong.config).contains("site-1-r1-new7.example.com").doesNotContain("old0.example.com");
    }

    // ---------- 移除 ----------

    @Test
    void removesOneDomainRepeatedly() {
        add(alice, 1, List.of("b.example.com"));
        for (int i = 0; i < 2; i++) {
            assertThat(remove(alice, 1, "A.example.com")).hasStatus(204);
            assertThat(domains(1)).containsExactly("b.example.com");
        }
        assertThat(kong.config).contains("b.example.com").doesNotContain("a.example.com");
    }

    @Test
    void siteRemainsWithoutDomains() {
        remove(alice, 1, "a.example.com");
        assertThat(domains(1)).isEmpty();
        assertThat(kong.config).isEqualTo("_format_version: '3.0'\n");
        assertThat(callAs(alice, HttpMethod.GET, "/api/v1/sites/1/certificates", null)).hasStatusOk()
                .bodyText().contains("\"data\":[]");
        assertThat(add(alice, 1, List.of("a.example.com"))).hasStatusOk().bodyText().contains("added");
        assertThat(kong.config).contains("site-1-r1-a.example.com");
    }

    // ---------- 移动 ----------

    @Test
    void movesDomainsWithCertificates() {
        callAs(alice, HttpMethod.POST, "/api/v1/sites", staticSite("", "c.example.com"));
        add(alice, 1, List.of("b.example.com"));
        worker.runOnce();
        assertThat(acme.issued).isEqualTo(3);
        kong.loads = 0;

        assertThat(move(alice, 1, 2, "b.example.com", "A.example.com")).hasStatusOk().bodyJson().isLenientlyEqualTo("""
                {"data":{"id":2,"domains":["c.example.com","b.example.com","a.example.com"]}}""");
        assertThat(kong.loads).as("一次生效").isEqualTo(1);
        assertThat(domains(1)).isEmpty();
        assertThat(kong.config).contains("site-2-r2-a.example.com").doesNotContain("site-1-r1");
        worker.runOnce();
        assertThat(acme.issued).as("证书一起保留").isEqualTo(3);

        assertThat(move(alice, 1, 2, "a.example.com")).as("重复调用").hasStatusOk();
        assertThat(move(alice, 2, 2, "a.example.com")).hasStatus(422);
    }

    @Test
    void movesAllOrNothing() {
        callAs(alice, HttpMethod.POST, "/api/v1/sites", staticSite("", "c.example.com"));
        callAs(bob, HttpMethod.POST, "/api/v1/sites", staticSite("", "bob.example.com"));
        assertThat(move(alice, 1, 2, "a.example.com", "bob.example.com", "x.example.com")).hasStatus(404)
                .bodyJson().isLenientlyEqualTo("""
                        {"errorCode":"DOMAIN_NOT_FOUND","details":{"domains":["bob.example.com","x.example.com"]}}""");
        assertThat(domains(1)).containsExactly("a.example.com");

        // 他人的站点与不存在的站点没有区别
        assertThat(move(alice, 1, 3, "a.example.com")).hasStatus(404).bodyText().contains("站点不存在:3");
        assertThat(move(alice, 1, 9, "a.example.com")).hasStatus(404).bodyText().contains("站点不存在:9");
        assertThat(move(bob, 1, 3, "a.example.com")).hasStatus(404);
    }

    @Test
    void usersCannotChangeSitesOfOthers() {
        assertThat(add(bob, 1, List.of("b.example.com"))).hasStatus(404);
        assertThat(remove(bob, 1, "a.example.com")).hasStatus(404);
        assertThat(callAs(bob, HttpMethod.POST, "/api/v1/sites/1/certificates/a.example.com/retry", null)).hasStatus(404);
        assertThat(domains(1)).containsExactly("a.example.com");
    }

    // ---------- 外部标识 ----------

    @Test
    void findsSiteByExternalRef() {
        String body = staticSite(",\"externalRef\":\"order-1\"", "b.example.com");
        assertThat(callAs(alice, HttpMethod.POST, "/api/v1/sites", body)).hasStatus(201)
                .bodyText().contains("\"externalRef\":\"order-1\"");
        assertThat(callAs(alice, HttpMethod.POST, "/api/v1/sites", body)).hasStatus(409).bodyJson().isLenientlyEqualTo("""
                {"errorCode":"EXTERNAL_REF_CONFLICT","details":{"siteId":2,"externalRef":"order-1"}}""");
        assertThat(callAs(bob, HttpMethod.POST, "/api/v1/sites", body.replace("b.example", "c.example")))
                .as("不同用户可以使用相同的标识").hasStatus(201);

        List<Integer> own = JsonPath.read(text(search(alice, "order-1")), "$.data[*].id");
        assertThat(own).containsExactly(2);
        List<Integer> all = JsonPath.read(text(search(KEY, "order-1")), "$.data[*].id");
        assertThat(all).as("管理员看到全部用户的").containsExactly(2, 3);
        assertThat(search(alice, "none")).hasStatusOk().bodyText().contains("\"data\":[]");
    }

    @Test
    void updateKeepsExternalRefUnlessGiven() {
        callAs(alice, HttpMethod.PUT, "/api/v1/sites/1", staticSite(",\"externalRef\":\"order-1\"", "a.example.com"));
        assertThat(callAs(alice, HttpMethod.PUT, "/api/v1/sites/1", staticSite("", "a.example.com"))).hasStatusOk()
                .bodyText().contains("\"externalRef\":\"order-1\"");
        assertThat(callAs(alice, HttpMethod.PUT, "/api/v1/sites/1", staticSite(",\"externalRef\":\"\"", "a.example.com")))
                .hasStatusOk().bodyText().contains("\"externalRef\":null");
    }

    private MvcTestResult search(String key, String externalRef) {
        return callAs(key, HttpMethod.GET, "/api/v1/sites?externalRef=" + externalRef, null);
    }
}
