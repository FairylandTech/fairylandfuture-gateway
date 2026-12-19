package com.fairylandfuture.gateway.application.service;

import com.fairylandfuture.gateway.FakeKong.Mode;
import com.fairylandfuture.gateway.IntegrationTest;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import java.io.UnsupportedEncodingException;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 站点的限流、IP 黑白名单和访问密钥。
 */
class ProtectionTest extends IntegrationTest {

    private static String protectedSite(String ipAllow, String ruleExtra) {
        return """
                {"name":"接口","domains":["api.example.com"],"ipAllow":[%s],"ipDeny":["10.0.0.9"],
                 "rules":[{"path":"/","type":"PROXY","upstream":"web"%s}]}""".formatted(ipAllow, ruleExtra);
    }

    @BeforeEach
    void createBackend() {
        createUpstream("web", "web:80");
    }

    @Test
    void savesAndReturnsProtection() {
        String body = protectedSite("\" 10.0.0.0/8 \",\"10.0.0.0/8\",\"2001:db8::1\"",
                ",\"requireKey\":true,\"rateLimit\":{\"second\":5,\"hour\":100}");
        String expected = """
                {"data":{"ipAllow":["10.0.0.0/8","2001:db8::1"],"ipDeny":["10.0.0.9"],
                 "rules":[{"requireKey":true,"rateLimit":{"second":5,"hour":100}}]}}""";
        assertThat(call(HttpMethod.POST, "/api/v1/sites", body)).hasStatus(201).bodyJson().isLenientlyEqualTo(expected);
        assertThat(call(HttpMethod.GET, "/api/v1/sites/1", null)).bodyJson().isLenientlyEqualTo(expected);
        assertThat(kong.config).contains("name: ip-restriction", "name: key-auth", "name: acl", "name: rate-limiting");
        reconcile();
        assertThat(kong.loads).as("列表查询与单个查询的结果一致,不重复下发").isEqualTo(2);
    }

    @Test
    void updateReplacesProtection() {
        call(HttpMethod.POST, "/api/v1/sites",
                protectedSite("\"10.0.0.0/8\"", ",\"requireKey\":true,\"rateLimit\":{\"minute\":5}"));

        assertThat(call(HttpMethod.PUT, "/api/v1/sites/1", site("api.example.com", "/", "web"))).hasStatusOk()
                .bodyJson().isLenientlyEqualTo("""
                        {"data":{"ipAllow":[],"ipDeny":[],"rules":[{"requireKey":false}]}}""");

        assertThat(kong.config).doesNotContain("plugins");
        assertThat(count("plugin_configs")).as("旧字段为空表示恢复继承,删除本层的覆盖").isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "10.0.0.0/33", "example.com", "10.0.0", "10.0.0.1-10.0.0.9", "2001:db8::/129"})
    void rejectsInvalidIp(String ip) {
        assertThat(call(HttpMethod.POST, "/api/v1/sites", protectedSite("\"" + ip + "\"", ""))).hasStatus(422);
        assertThat(count("sites")).isZero();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {"{}", "{\"second\":0}", "{\"minute\":-1}", "{\"second\":10,\"minute\":5}",
            "{\"second\":10,\"hour\":5}"})
    void rejectsInvalidRateLimit(String limit) {
        assertThat(call(HttpMethod.POST, "/api/v1/sites", protectedSite("", ",\"rateLimit\":" + limit)))
                .hasStatus(422);
    }

    @Test
    void staticRulesCannotRequireKey() {
        assertThat(call(HttpMethod.POST, "/api/v1/sites", """
                {"name":"a","domains":["a.example.com"],"rules":[{"path":"/","type":"STATIC","requireKey":true}]}"""))
                .hasStatus(422).bodyText().contains("requireKey");
    }

    @Test
    void createsAndDeletesSiteKey() throws UnsupportedEncodingException {
        createSite("a.example.com", "/", "web");
        MvcTestResult created = createKey(1);
        assertThat(created).hasStatus(201);
        String key = JsonPath.read(created.getResponse().getContentAsString(), "$.data.key");

        assertThat(key).startsWith("gsk_");
        assertThat(kong.config).contains("username: site-1-key-1", "key: " + key, "group: site-1");
        assertThat(call(HttpMethod.GET, "/api/v1/sites/1/keys", null)).bodyText()
                .contains(key.substring(0, 10)).doesNotContain(key);
        assertThat(jdbc.sql("select position(convert_to(?, 'UTF8') in secret) from site_keys").param(key)
                .query(Integer.class).single()).as("加密保存").isZero();
        assertThat(call(HttpMethod.GET, "/api/v1/audit-logs", null)).bodyText()
                .contains("访问密钥 ci(gsk_").doesNotContain(key);

        assertThat(call(HttpMethod.DELETE, "/api/v1/sites/1/keys/1", null)).hasStatus(204);
        assertThat(kong.config).doesNotContain("consumers");
    }

    @Test
    void keysBelongToOneSite() {
        createSite("a.example.com", "/", "web");
        createSite("b.example.com", "/", "web");
        createKey(1);
        assertThat(call(HttpMethod.DELETE, "/api/v1/sites/2/keys/1", null)).hasStatus(404);
        assertThat(createKey(9)).hasStatus(404);
        assertThat(call(HttpMethod.GET, "/api/v1/sites/9/keys", null)).hasStatus(404);

        call(HttpMethod.DELETE, "/api/v1/sites/1", null);
        assertThat(count("site_keys")).isZero();
        assertThat(kong.config).doesNotContain("consumers");
    }

    @Test
    void rollsBackKeyWhenKongFails() {
        createSite("a.example.com", "/", "web");
        kong.mode = Mode.ERROR;
        assertThat(createKey(1)).hasStatus(503);
        assertThat(count("site_keys")).isZero();
    }

    private MvcTestResult createKey(long siteId) {
        return call(HttpMethod.POST, "/api/v1/sites/" + siteId + "/keys", "{\"name\":\"ci\"}");
    }
}
