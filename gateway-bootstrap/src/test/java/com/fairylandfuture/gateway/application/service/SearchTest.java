package com.fairylandfuture.gateway.application.service;

import com.fairylandfuture.gateway.IntegrationTest;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 全局搜索。普通用户能搜到什么,见 AccessTest。
 */
class SearchTest extends IntegrationTest {

    private static String text(MvcTestResult result) {
        return new String(result.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8);
    }

    private static List<String> names(MvcTestResult result, String group) {
        return JsonPath.read(text(result), "$.data." + group + ".items[*].name");
    }

    @BeforeEach
    void upstream() {
        createUpstream("web", "web:80");
    }

    @Test
    void findsSitesByNameExternalRefAndDomain() {
        addSite("Shop Front", "order-1", "www.shop.example.com", "other.example.org", "api.shop.example.com");
        addSite("Blog", "SHOP-42", "blog.example.com");
        addSite("Docs", null, "docs.example.net");
        int loads = kong.loads;
        int logs = count("audit_logs");

        MvcTestResult result = search("q=shop");

        assertThat(result).hasStatusOk().bodyJson().isLenientlyEqualTo("""
                {"data":{"sites":{"hasMore":false,"items":[
                {"name":"Blog","owner":"admin","externalRef":"SHOP-42","domainCount":1,
                 "matchedDomain":null,"matchedDomainCount":0},
                {"name":"Shop Front","owner":"admin","externalRef":"order-1","domainCount":3,
                 "matchedDomain":"www.shop.example.com","matchedDomainCount":2}]}}}""");
        assertThat(names(result, "sites")).as("同一档按名称排序").containsExactly("Blog", "Shop Front");
        assertThat(names(search("q=example.net"), "sites")).containsExactly("Docs");
        assertThat(names(search("q=order-1"), "sites")).containsExactly("Shop Front");
        assertThat(search("q=other.example")).bodyJson().extractingPath("$.data.sites.items[0].matchedDomain")
                .isEqualTo("other.example.org");
        assertThat(names(search("q=nothing"), "sites")).isEmpty();
        assertThat(kong.loads).as("只查询,不下发配置").isEqualTo(loads);
        assertThat(count("audit_logs")).as("查询不记入操作日志").isEqualTo(logs);
    }

    @Test
    void ranksExactThenPrefixThenContains() {
        addSite("Mapi", null, "y.example.com");
        addSite("Payments", null, "api.pay.example.com");
        addSite("Apis", null, "z.example.com");
        addSite("API", null, "x.example.com");

        assertThat(names(search("q=api"), "sites")).containsExactly("API", "Apis", "Payments", "Mapi");
        assertThat(names(search("q=api.pay.example.com"), "sites")).containsExactly("Payments");
    }

    @Test
    void findsUpstreamsByNameAndTarget() {
        createUpstream("billing", "billing:9090");
        assertThat(call(HttpMethod.POST, "/api/v1/upstreams",
                "{\"name\":\"orders\",\"targets\":[\"orders-a:8080\",\"orders-b:9090\"]}")).hasStatus(201);

        MvcTestResult result = search("q=:9090");
        assertThat(result).bodyJson().isLenientlyEqualTo("""
                {"data":{"upstreams":{"hasMore":false,"items":[
                {"name":"billing","targets":["billing:9090"],"matchedTarget":"billing:9090"},
                {"name":"orders","targets":["orders-a:8080","orders-b:9090"],"matchedTarget":"orders-b:9090"}]}}}""");
        assertThat(names(result, "upstreams")).containsExactly("billing", "orders");
        assertThat(search("q=ORDERS")).bodyJson().isLenientlyEqualTo("""
                {"data":{"upstreams":{"items":[{"name":"orders","matchedTarget":"orders-a:8080"}]}}}""");
        assertThat(names(search("q=web:80"), "upstreams")).containsExactly("web");
    }

    @Test
    void findsUsersForAdmins() {
        createUser("alice");
        createUser("malice");

        MvcTestResult result = search("q=alice");
        assertThat(result).bodyJson().isLenientlyEqualTo("""
                {"data":{"users":{"hasMore":false,"items":[
                {"name":"alice","role":"USER","enabled":true},{"name":"malice","role":"USER","enabled":true}]}}}""");
        assertThat(names(result, "users")).containsExactly("alice", "malice");
        assertThat(names(search("q=ADMIN"), "users")).containsExactly("admin");
    }

    /**
     * 请求的地址会被编码,% 和 \ 原样写在 q 里。
     */
    @Test
    void matchesWildcardsLiterally() {
        addSite("100%_Off", null, "promo.example.com");
        addSite("100 Off", null, "sale.example.com");
        createUser("a_b");
        createUser("axb");

        assertThat(names(search("q=100%_"), "sites")).containsExactly("100%_Off");
        assertThat(names(search("q=%"), "sites")).containsExactly("100%_Off");
        assertThat(names(search("q=a_b"), "users")).containsExactly("a_b");
        assertThat(names(search("q=\\"), "sites")).isEmpty();
        assertThat(names(search("q= PROMO.Example "), "sites")).as("去掉首尾空格,不区分大小写")
                .containsExactly("100%_Off");
    }

    @Test
    void limitsEachGroup() {
        for (int i = 1; i <= 3; i++) {
            createUpstream("svc-" + i, "svc-" + i + ":80");
        }

        assertThat(search("q=svc&limit=2")).bodyJson().isLenientlyEqualTo("""
                {"data":{"upstreams":{"hasMore":true,"items":[{"name":"svc-1"},{"name":"svc-2"}]}}}""");
        assertThat(search("q=svc&limit=3")).bodyJson().extractingPath("$.data.upstreams.hasMore").isEqualTo(false);
        assertThat(names(search("q=svc"), "upstreams")).as("默认 5 个").hasSize(3);
        assertThat(names(search("q=svc&limit=0"), "upstreams")).as("小于 1 时按 1").hasSize(1);
        assertThat(names(search("q=svc&limit=100"), "upstreams")).as("大于 20 时按 20").hasSize(3);
    }

    @Test
    void rejectsMissingOrInvalidKeyword() {
        assertThat(search("")).hasStatus(400).bodyJson().extractingPath("$.errorCode").isEqualTo("BAD_REQUEST");
        // 请求的地址会被编码,这里直接写空格
        assertThat(search("q=  ")).hasStatus(422).bodyJson()
                .extractingPath("$.errorCode").isEqualTo("VALIDATION_FAILED");
        assertThat(search("q=" + "a".repeat(254))).hasStatus(422);
        assertThat(search("q=" + "a".repeat(253))).hasStatusOk();
    }

    private void addSite(String name, String externalRef, String... domains) {
        String list = Arrays.stream(domains).map(domain -> "\"" + domain + "\"").collect(Collectors.joining(","));
        assertThat(call(HttpMethod.POST, "/api/v1/sites", """
                {"name":"%s","externalRef":%s,"domains":[%s],"rules":[{"path":"/","type":"PROXY","upstream":"web"}]}"""
                .formatted(name, externalRef == null ? "null" : "\"" + externalRef + "\"", list))).hasStatus(201);
    }

    private void createUser(String name) {
        assertThat(call(HttpMethod.POST, "/api/v1/users", "{\"name\":\"%s\",\"role\":\"USER\"}".formatted(name)))
                .hasStatus(201);
    }

    private MvcTestResult search(String query) {
        return call(HttpMethod.GET, "/api/v1/search?" + query, null);
    }
}
