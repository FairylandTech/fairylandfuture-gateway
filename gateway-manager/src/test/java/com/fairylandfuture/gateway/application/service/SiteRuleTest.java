package com.fairylandfuture.gateway.application.service;

import com.fairylandfuture.gateway.IntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 规则的编号:修改站点时保留,Kong 的服务名按编号命名。
 */
class SiteRuleTest extends IntegrationTest {

    private static String siteWith(String rules) {
        return """
                {"name":"站点","domains":["a.example.com"],"rules":[%s]}""".formatted(rules);
    }

    private static String proxy(String path) {
        return """
                {"path":"%s","type":"PROXY","upstream":"web"}""".formatted(path);
    }

    private static String proxy(long ruleId, String path) {
        return """
                {"ruleId":%d,"path":"%s","type":"PROXY","upstream":"web"}""".formatted(ruleId, path);
    }

    @BeforeEach
    void createBackend() {
        createUpstream("web", "web:80");
    }

    private MvcTestResult update(long siteId, String rules) {
        return call(HttpMethod.PUT, "/api/v1/sites/" + siteId, siteWith(rules));
    }

    /**
     * 站点的规则,按顺序,每条为“编号 路径”。
     */
    private List<String> rules(long siteId) {
        return jdbc.sql("select id || ' ' || path from site_rules where site_id = ? order by position")
                .param(siteId).query(String.class).list();
    }

    @Test
    void createAssignsRuleIds() {
        assertThat(call(HttpMethod.POST, "/api/v1/sites", siteWith(proxy("/a") + "," + proxy("/b"))))
                .hasStatus(201).bodyJson().isLenientlyEqualTo("""
                        {"data":{"rules":[{"ruleId":1,"path":"/a"},{"ruleId":2,"path":"/b"}]}}""");
        assertThat(call(HttpMethod.GET, "/api/v1/sites/1", null)).bodyText()
                .as("ruleId 在每条规则的最前面").contains("\"rules\":[{\"ruleId\":1,\"path\":\"/a\"");
        assertThat(kong.config).contains("- name: site-1-r1\n", "- name: site-1-r2\n", "- name: site-1-r2-a.example.com");
    }

    @Test
    void createDoesNotAcceptRuleIds() {
        int loads = kong.loads;
        assertThat(call(HttpMethod.POST, "/api/v1/sites", siteWith(proxy(1, "/a")))).hasStatus(422)
                .bodyText().contains("新建站点时不能指定 ruleId");
        assertThat(count("sites")).isZero();
        assertThat(kong.loads).isEqualTo(loads);
    }

    @Test
    void updateKeepsRuleIdsAndServiceNames() {
        call(HttpMethod.POST, "/api/v1/sites", siteWith(proxy("/a") + "," + proxy("/b") + "," + proxy("/c")));

        assertThat(call(HttpMethod.PUT, "/api/v1/sites/1", """
                {"name":"改名","domains":["a.example.com"],"rules":[%s,%s,%s]}"""
                .formatted(proxy("/a"), proxy("/b"), proxy("/c")))).hasStatusOk();
        assertThat(rules(1)).as("只改名称").containsExactly("1 /a", "2 /b", "3 /c");

        assertThat(update(1, proxy("/c") + "," + proxy("/a") + "," + proxy("/b"))).hasStatusOk()
                .bodyJson().isLenientlyEqualTo("""
                        {"data":{"rules":[{"ruleId":3,"path":"/c"},{"ruleId":1,"path":"/a"},{"ruleId":2,"path":"/b"}]}}""");
        assertThat(rules(1)).as("调整顺序").containsExactly("3 /c", "1 /a", "2 /b");
        assertThat(kong.config).contains("- name: site-1-r3\n", "- name: site-1-r1\n", "- name: site-1-r2\n")
                .doesNotContain("site-1-r4");

        assertThat(update(1, proxy(2, "/b2") + "," + proxy("/c"))).hasStatusOk();
        assertThat(rules(1)).as("带编号改路径,删除没有提交的规则").containsExactly("2 /b2", "3 /c");
        assertThat(kong.config).contains("- name: site-1-r2\n").doesNotContain("site-1-r1");

        assertThat(update(1, proxy(3, "/b2") + "," + proxy(2, "/c"))).hasStatusOk();
        assertThat(rules(1)).as("交换两条规则的路径").containsExactly("3 /b2", "2 /c");

        assertThat(update(1, proxy("/c") + "," + proxy("/new"))).hasStatusOk();
        assertThat(rules(1)).as("新规则得到新编号").containsExactly("2 /c", "4 /new");
    }

    /**
     * 原有规则 1 的路径是 /a。先列出没有编号的 /a,再把规则 1 改到 /b:规则 1 已经按编号对应到 /b,所以 /a 是新的规则。
     * 交换提交的顺序,结果相同。
     */
    @Test
    void matchingDoesNotDependOnOrder() {
        call(HttpMethod.POST, "/api/v1/sites", siteWith(proxy("/a")));
        assertThat(update(1, proxy("/a") + "," + proxy(1, "/b"))).hasStatusOk();
        assertThat(rules(1)).containsExactly("2 /a", "1 /b");

        call(HttpMethod.POST, "/api/v1/sites", """
                {"name":"站点","domains":["b.example.com"],"rules":[%s]}""".formatted(proxy("/a")));
        assertThat(call(HttpMethod.PUT, "/api/v1/sites/2", """
                {"name":"站点","domains":["b.example.com"],"rules":[%s,%s]}""".formatted(proxy(3, "/b"), proxy("/a"))))
                .hasStatusOk();
        assertThat(rules(2)).containsExactly("3 /b", "4 /a");
    }

    @Test
    void rejectsInvalidRuleIds() {
        call(HttpMethod.POST, "/api/v1/sites", siteWith(proxy("/a") + "," + proxy("/b")));
        call(HttpMethod.POST, "/api/v1/sites", """
                {"name":"其他","domains":["b.example.com"],"rules":[%s]}""".formatted(proxy("/c")));
        int loads = kong.loads;

        assertThat(update(1, proxy(1, "/a") + "," + proxy(1, "/b"))).hasStatus(422).bodyJson()
                .isLenientlyEqualTo("""
                        {"errorCode":"VALIDATION_FAILED","message":"ruleId 重复:1","details":{"ruleId":1}}""");
        assertThat(update(1, proxy(3, "/c"))).as("其他站点的规则").hasStatus(422).bodyJson()
                .isLenientlyEqualTo("""
                        {"errorCode":"VALIDATION_FAILED","details":{"ruleId":3}}""");
        assertThat(update(1, proxy(9, "/a"))).as("编号无效时不改为按路径对应").hasStatus(422);

        assertThat(rules(1)).containsExactly("1 /a", "2 /b");
        assertThat(rules(2)).containsExactly("3 /c");
        assertThat(kong.loads).isEqualTo(loads);
    }

    @Test
    void staticRulesKeepStripPrefix() {
        call(HttpMethod.POST, "/api/v1/sites", siteWith("""
                {"path":"/docs/","type":"STATIC","stripPrefix":false},{"path":"/old","type":"STATIC","stripPrefix":false}"""));

        assertThat(update(1, """
                {"ruleId":1,"path":"/manual/","type":"STATIC"},{"path":"/old/","type":"STATIC"},
                {"path":"/new/","type":"STATIC"}""")).hasStatusOk().bodyJson().isLenientlyEqualTo("""
                {"data":{"rules":[{"ruleId":1,"path":"/manual/","stripPrefix":false},
                                  {"ruleId":3,"path":"/old/","stripPrefix":false},
                                  {"ruleId":4,"path":"/new/","stripPrefix":true}]}}""");

        assertThat(update(1, """
                {"ruleId":1,"path":"/manual/","type":"PROXY","upstream":"web"},{"path":"/old/","type":"STATIC"}"""))
                .hasStatusOk();
        assertThat(update(1, """
                {"ruleId":1,"path":"/manual/","type":"STATIC"},{"path":"/old/","type":"STATIC"}"""))
                .as("PROXY 改回 STATIC 时按新的规则处理").hasStatusOk().bodyJson().isLenientlyEqualTo("""
                        {"data":{"rules":[{"ruleId":1,"stripPrefix":true},{"ruleId":3,"stripPrefix":false}]}}""");
    }

    /**
     * 原地修改时,可以为空的列要写入 NULL,不能保留旧值。
     */
    @Test
    void updateClearsOptionalColumns() {
        call(HttpMethod.POST, "/api/v1/sites", siteWith("""
                {"path":"/a","type":"PROXY","upstream":"web","websocket":true,"requireKey":true,"readTimeout":360,
                 "rateLimit":{"second":5,"minute":60,"hour":600}}"""));

        assertThat(count("plugin_configs")).isEqualTo(2);

        assertThat(update(1, proxy("/a"))).hasStatusOk();
        assertThat(jdbc.sql("select concat_ws(',', websocket, read_timeout) from site_rules where id = 1")
                .query(String.class).single()).isEqualTo("f");
        assertThat(count("plugin_configs")).as("访问密钥和限流的覆盖一起删除").isZero();

        call(HttpMethod.PUT, "/api/v1/sites/1", siteWith("""
                {"path":"/a","type":"PROXY","upstream":"web","readTimeout":60,"rateLimit":{"second":1}}"""));
        assertThat(update(1, """
                {"ruleId":1,"path":"/a","type":"STATIC"}""")).hasStatusOk();
        assertThat(jdbc.sql("""
                select concat_ws(',', type, upstream_id, read_timeout, strip_prefix) from site_rules where id = 1""")
                .query(String.class).single()).isEqualTo("STATIC,t");
        assertThat(count("plugin_configs")).isZero();
    }

    /**
     * 违反提交时才检查的约束时,在下发前失败,不能等 Kong 加载了配置才在提交时失败。
     */
    @Test
    void deferredConstraintsAreCheckedBeforePublishing() {
        call(HttpMethod.POST, "/api/v1/sites", siteWith(proxy("/a")));
        int loads = kong.loads;
        AtomicBoolean inserted = new AtomicBoolean();

        assertThatThrownBy(() -> publisher.change(() -> {
            jdbc.sql("""
                    insert into site_rules (site_id, position, path, type, websocket, spa_fallback)
                    values (1, 0, '/b', 'STATIC', false, false)""").update();
            inserted.set(true);
            return null;
        })).isInstanceOf(DataIntegrityViolationException.class);

        assertThat(inserted).as("插入时没有检查").isTrue();
        assertThat(kong.loads).isEqualTo(loads);
        assertThat(rules(1)).containsExactly("1 /a");
    }
}
