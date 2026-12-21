package com.fairylandfuture.gateway.application.service;

import com.fairylandfuture.gateway.IntegrationTest;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 插件接口:各层的设置、生效结果、权限、初始插件、与站点接口的配合,以及变更预览。
 */
class PluginApiTest extends IntegrationTest {

    private static final String SITES = "/api/v1/sites/";

    private String alice;

    private static String text(MvcTestResult result) {
        return new String(result.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8);
    }

    private static String rateLimit(String config) {
        return "{\"mode\":\"OVERRIDE\",\"config\":" + config + "}";
    }

    @BeforeEach
    void createSite() {
        createUpstream("web", "web:80");
        int id = JsonPath.read(text(call(HttpMethod.POST, "/api/v1/users", "{\"name\":\"alice\",\"role\":\"USER\"}")),
                "$.data.id");
        alice = JsonPath.read(text(call(HttpMethod.POST, "/api/v1/users/" + id + "/api-keys", "{\"name\":\"k\"}")),
                "$.data.key");
        assertThat(callAs(alice, HttpMethod.POST, "/api/v1/sites", """
                {"name":"订单","domains":["api.example.com"],
                 "rules":[{"path":"/api/","type":"PROXY","upstream":"web"},{"path":"/orders/","type":"PROXY","upstream":"web"},
                          {"path":"/public/","type":"STATIC"}]}""")).hasStatus(201);
    }

    private MvcTestResult put(String key, String path, String body) {
        return callAs(key, HttpMethod.PUT, path, body);
    }

    // ---------- 目录 ----------

    @Test
    void catalogListsScopesTheCallerCanUse() {
        assertThat(callAs(alice, HttpMethod.GET, "/api/v1/plugins", null)).hasStatusOk().bodyJson().isLenientlyEqualTo("""
                {"data":[{"name":"ip-restriction","scopes":["SITE","RULE"],"ruleTypes":["PROXY","STATIC"]},
                         {"name":"key-auth","scopes":["SITE","RULE"],"ruleTypes":["PROXY"]},
                         {"name":"rate-limiting","scopes":["SITE","RULE"]},{"name":"cors"},
                         {"name":"request-size-limiting"}]}""");
        assertThat(call(HttpMethod.GET, "/api/v1/plugins", null)).bodyJson().isLenientlyEqualTo("""
                {"data":[{"name":"ip-restriction","scopes":["GLOBAL","SITE","RULE"]},{"name":"key-auth","scopes":["SITE","RULE"]},
                         {"name":"rate-limiting","scopes":["GLOBAL","SITE","RULE"]},{"name":"cors"},
                         {"name":"request-size-limiting"}]}""");
        assertThat(callAs(alice, HttpMethod.GET, "/api/v1/plugins/request-size-limiting/schema", null)).hasStatusOk()
                .bodyJson().isLenientlyEqualTo("""
                        {"data":{"fields":[
                          {"name":"allowedPayloadSize","type":"INTEGER","required":true,"defaultValue":128,"minimum":1},
                          {"name":"sizeUnit","type":"ENUM","required":false,"defaultValue":"megabytes",
                           "options":["megabytes","kilobytes","bytes"]}]}}""");
        assertThat(callAs(alice, HttpMethod.GET, "/api/v1/plugins/acl/schema", null)).hasStatus(404);
    }

    // ---------- 设置和生效结果 ----------

    /**
     * 设计文档的例子:站点每秒 50 次,规则 2 禁用后再恢复继承。
     */
    @Test
    void ruleInheritsSiteSetting() {
        assertThat(put(alice, SITES + "1/plugins/rate-limiting", rateLimit("{\"second\":50}"))).hasStatusOk()
                .bodyJson().isLenientlyEqualTo("""
                        {"data":{"name":"rate-limiting","scope":"SITE","siteId":1,"mode":"OVERRIDE",
                                 "config":{"second":50},"overriddenByEnforced":false}}""");
        assertThat(kong.config.split("name: rate-limiting", -1)).as("两条 PROXY 规则和一条 STATIC 规则").hasSize(4);
        assertThat(put(alice, SITES + "1/rules/2/plugins/rate-limiting", "{\"mode\":\"DISABLED\"}")).hasStatusOk();
        assertThat(kong.config.split("name: rate-limiting", -1)).hasSize(3);

        assertThat(callAs(alice, HttpMethod.DELETE, SITES + "1/rules/2/plugins/rate-limiting", null)).hasStatus(204);

        assertThat(callAs(alice, HttpMethod.GET, SITES + "1/rules/2/plugins/effective", null)).hasStatusOk()
                .bodyJson().isLenientlyEqualTo("""
                        {"data":{"siteId":1,"ruleId":2,"path":"/orders/","rateLimitBy":"IP","httpRedirectStatus":308,
                         "plugins":[{"name":"ip-restriction","mode":"INHERIT","enabled":false},
                                    {"name":"key-auth","mode":"INHERIT","enabled":false,"source":"NONE"},
                                    {"name":"rate-limiting","mode":"INHERIT","enabled":true,"source":"SITE",
                                     "enforced":false,"config":{"second":50}},
                                    {"name":"cors","enabled":false},{"name":"request-size-limiting","enabled":false}]}}""");
        assertThat(callAs(alice, HttpMethod.GET, SITES + "1/plugins", null)).bodyJson()
                .isLenientlyEqualTo("{\"data\":[{\"name\":\"rate-limiting\"}]}");
        assertThat(callAs(alice, HttpMethod.GET, SITES + "1/rules/2/plugins", null)).bodyJson()
                .isLenientlyEqualTo("{\"data\":[]}");
        assertThat(call(HttpMethod.GET, "/api/v1/audit-logs?limit=1", null)).bodyText()
                .contains("插件 rate-limiting:站点 1 的规则 2恢复继承");
    }

    /**
     * 规则只追加 deny 时继承站点的白名单,同时提交 allow: [] 时清空。经过 JSONB 保存和读回后仍然能区分。
     */
    @Test
    void omittedAllowInheritsAndEmptyAllowClears() {
        put(alice, SITES + "1/plugins/ip-restriction", "{\"mode\":\"OVERRIDE\",\"config\":{\"allow\":[\"203.0.113.0/24\"]}}");
        String effective = SITES + "1/rules/1/plugins/effective";
        put(alice, SITES + "1/rules/1/plugins/ip-restriction", "{\"mode\":\"OVERRIDE\",\"config\":{\"deny\":[\"192.0.2.1\"]}}");
        assertThat(callAs(alice, HttpMethod.GET, SITES + "1/rules/1/plugins", null)).bodyJson()
                .isLenientlyEqualTo("{\"data\":[{\"config\":{\"deny\":[\"192.0.2.1\"]}}]}");
        assertThat(callAs(alice, HttpMethod.GET, SITES + "1/rules/1/plugins", null)).bodyText().doesNotContain("allow");
        assertThat(callAs(alice, HttpMethod.GET, effective, null)).bodyJson().isLenientlyEqualTo("""
                {"data":{"plugins":[{"name":"ip-restriction","config":{"allow":["203.0.113.0/24"],"deny":["192.0.2.1"]},
                 "sources":{"allow":"SITE","deny":["RULE"]}},{},{},{},{}]}}""");

        put(alice, SITES + "1/rules/1/plugins/ip-restriction",
                "{\"mode\":\"OVERRIDE\",\"config\":{\"allow\":[],\"deny\":[\"192.0.2.1\"]}}");
        reconcile();
        assertThat(callAs(alice, HttpMethod.GET, effective, null)).bodyJson().isLenientlyEqualTo("""
                {"data":{"plugins":[{"name":"ip-restriction","config":{"allow":[],"deny":["192.0.2.1"]},
                 "sources":{"allow":"RULE"}},{},{},{},{}]}}""");
    }

    @Test
    void unchangedSettingsAreNotPublishedAgain() {
        put(alice, SITES + "1/plugins/rate-limiting", rateLimit("{\"second\":50}"));
        int loads = kong.loads;
        assertThat(put(alice, SITES + "1/plugins/rate-limiting", rateLimit("{\"second\":50.0}"))).hasStatusOk();
        assertThat(kong.loads).isEqualTo(loads);
        assertThat(callAs(alice, HttpMethod.DELETE, SITES + "1/plugins/rate-limiting", null)).hasStatus(204);
        assertThat(callAs(alice, HttpMethod.DELETE, SITES + "1/plugins/rate-limiting", null)).hasStatus(204);
        assertThat(kong.loads).as("重复删除不重新下发").isEqualTo(loads + 1);
    }

    @Test
    void rejectsInvalidSettings() {
        assertThat(put(alice, SITES + "1/plugins/acl", "{\"mode\":\"OVERRIDE\",\"config\":{}}")).hasStatus(404);
        assertThat(put(alice, SITES + "1/rules/3/plugins/key-auth", "{\"mode\":\"OVERRIDE\",\"config\":{}}"))
                .hasStatus(422).bodyText().contains("不适用于 STATIC 规则");
        assertThat(put(alice, SITES + "1/plugins/rate-limiting", "{\"mode\":\"OVERRIDE\",\"config\":{\"second\":5},"
                + "\"enforced\":true}")).hasStatus(422);
        assertThat(put(alice, SITES + "1/plugins/rate-limiting", "{\"mode\":\"INHERIT\"}")).hasStatus(422);
        assertThat(put(alice, SITES + "1/plugins/ip-restriction", "{\"mode\":\"OVERRIDE\",\"config\":{\"allow\":null}}"))
                .hasStatus(422).bodyJson().isLenientlyEqualTo("""
                        {"errorCode":"VALIDATION_FAILED","details":{"plugin":"ip-restriction","field":"allow"}}""");
        assertThat(put(alice, SITES + "1/rules/9/plugins/rate-limiting", rateLimit("{\"second\":5}"))).hasStatus(404)
                .bodyJson().isLenientlyEqualTo("{\"errorCode\":\"NOT_FOUND\"}");
        assertThat(put(KEY, SITES + "9/plugins/rate-limiting", rateLimit("{\"second\":5}"))).hasStatus(404)
                .bodyJson().isLenientlyEqualTo("{\"errorCode\":\"SITE_NOT_FOUND\"}");
        assertThat(put(KEY, "/api/v1/global/plugins/key-auth", "{\"mode\":\"OVERRIDE\",\"config\":{}}")).hasStatus(422);
        assertThat(put(KEY, "/api/v1/global/plugins/rate-limiting", "{\"mode\":\"DISABLED\"}")).hasStatus(422);
        assertThat(put(KEY, "/api/v1/global/plugins/ip-restriction",
                "{\"mode\":\"OVERRIDE\",\"config\":{\"allow\":[\"10.0.0.0/8\"]}}")).hasStatus(422);
        assertThat(put(alice, "/api/v1/global/plugins/rate-limiting", rateLimit("{\"second\":5}"))).hasStatus(403);
        assertThat(count("plugin_configs")).isZero();
    }

    /**
     * 强制时下级的设置保留,标为被覆盖。普通用户只能看到全局黑名单的条数,看不到地址。
     */
    @Test
    void enforcedGlobalSettings() {
        put(alice, SITES + "1/plugins/rate-limiting", rateLimit("{\"second\":10}"));
        put(alice, SITES + "1/plugins/ip-restriction", "{\"mode\":\"OVERRIDE\",\"config\":{\"deny\":[\"192.0.2.1\"]}}");
        assertThat(put(KEY, "/api/v1/global/plugins/rate-limiting",
                "{\"mode\":\"OVERRIDE\",\"config\":{\"second\":100},\"enforced\":true}")).hasStatusOk();
        assertThat(put(KEY, "/api/v1/global/plugins/ip-restriction",
                "{\"mode\":\"OVERRIDE\",\"config\":{\"deny\":[\"198.51.100.0/24\"]},\"enforced\":true}")).hasStatusOk();

        assertThat(callAs(alice, HttpMethod.GET, SITES + "1/plugins", null)).bodyJson().isLenientlyEqualTo("""
                {"data":[{"name":"ip-restriction","overriddenByEnforced":false,"globalDenyEnforced":true},
                         {"name":"rate-limiting","overriddenByEnforced":true,"config":{"second":10}}]}""");
        put(alice, SITES + "1/rules/1/plugins/ip-restriction", "{\"mode\":\"DISABLED\"}");
        String effective = SITES + "1/rules/1/plugins/effective";
        assertThat(callAs(alice, HttpMethod.GET, effective, null)).bodyJson().isLenientlyEqualTo("""
                {"data":{"plugins":[
                  {"name":"ip-restriction","mode":"DISABLED","enabled":true,"config":{"allow":[],"deny":[]},
                   "sources":{"allow":"RULE","deny":["GLOBAL"]},"enforcedFields":["deny"],"globalDenyCount":1},
                  {"name":"key-auth"},
                  {"name":"rate-limiting","source":"GLOBAL","enforced":true,"config":{"second":100}},
                  {"name":"cors"},{"name":"request-size-limiting"}]}}""");
        assertThat(callAs(alice, HttpMethod.GET, effective, null)).bodyText().doesNotContain("198.51.100.0/24");
        assertThat(call(HttpMethod.GET, effective, null)).bodyText().contains("198.51.100.0/24");
        assertThat(kong.config).contains("- 198.51.100.0/24", "second: 100").doesNotContain("second: 10\n");
    }

    // ---------- 站点接口 ----------

    /**
     * 设计文档的例子:新建站点时限制来源,/private/ 要求访问密钥。第一份配置就带着保护,只下发一次。
     */
    @Test
    void initialPluginsArePublishedWithTheSite() {
        int loads = kong.loads;
        String body = """
                {"name":"订单接口","domains":["private.example.com"],
                 "initialPlugins":{"ip-restriction":{"mode":"OVERRIDE","config":{"allow":["203.0.113.0/24"]}}},
                 "rules":[{"path":"/private/","type":"PROXY","upstream":"web",
                           "initialPlugins":{"key-auth":{"mode":"OVERRIDE","config":{}}}}]}""";
        assertThat(callAs(alice, HttpMethod.POST, "/api/v1/sites", body)).hasStatus(201).bodyJson()
                .isLenientlyEqualTo("{\"data\":{\"id\":2,\"ipAllow\":[\"203.0.113.0/24\"],\"rules\":[{\"ruleId\":4,\"requireKey\":true}]}}");
        assertThat(kong.loads).isEqualTo(loads + 1);
        String privateService = kong.config.substring(kong.config.indexOf("- name: site-2-r4\n"));
        assertThat(privateService).contains("- 203.0.113.0/24", "name: key-auth", "- site-2");

        String invalid = body.replace("private.example.com", "other.example.com").replace("{\"allow\"", "{\"allows\"");
        assertThat(callAs(alice, HttpMethod.POST, "/api/v1/sites", invalid)).hasStatus(422);
        assertThat(count("sites")).isEqualTo(2);
        assertThat(kong.loads).as("无效时不下发").isEqualTo(loads + 1);

        String mixed = body.replace("private.example.com", "other.example.com").replace("\"rules\"", "\"ipDeny\":[],\"rules\"");
        assertThat(callAs(alice, HttpMethod.POST, "/api/v1/sites", mixed)).hasStatus(422).bodyText()
                .contains("不能与 initialPlugins 或 preservePlugins 一起使用");
    }

    @Test
    void preservePluginsKeepsSettingsAndAcceptsInitialPluginsOnNewRules() {
        put(alice, SITES + "1/plugins/rate-limiting", rateLimit("{\"second\":50}"));
        put(alice, SITES + "1/rules/1/plugins/key-auth", "{\"mode\":\"OVERRIDE\",\"config\":{}}");
        String rules = """
                [{"ruleId":1,"path":"/api/","type":"PROXY","upstream":"web"},
                 {"path":"/new/","type":"PROXY","upstream":"web","initialPlugins":{"key-auth":{"mode":"DISABLED"}}}]""";
        int loads = kong.loads;
        assertThat(put(alice, SITES + "1", """
                {"name":"改名","domains":["api.example.com"],"preservePlugins":true,"rules":%s}""".formatted(rules)))
                .hasStatusOk();
        assertThat(kong.loads).as("新规则和它的插件一次下发").isEqualTo(loads + 1);
        assertThat(jdbc.sql("select concat_ws(' ', scope_type, rule_id, plugin_name, mode) from plugin_configs order by id")
                .query(String.class).list())
                .containsExactly("SITE rate-limiting OVERRIDE", "RULE 1 key-auth OVERRIDE", "RULE 4 key-auth DISABLED");

        assertThat(put(alice, SITES + "1", """
                {"name":"改名","domains":["api.example.com"],"preservePlugins":true,
                 "rules":[{"ruleId":1,"path":"/api/","type":"PROXY","upstream":"web",
                           "initialPlugins":{"cors":{"mode":"OVERRIDE","config":{"origins":["*"]}}}}]}"""))
                .as("已有的规则").hasStatus(422).bodyText().contains("已经存在,不能使用 initialPlugins");
        assertThat(put(alice, SITES + "1", """
                {"name":"改名","domains":["api.example.com"],"rules":%s}""".formatted(rules)))
                .as("没有 preservePlugins").hasStatus(422);
        assertThat(put(alice, SITES + "1", """
                {"name":"改名","domains":["api.example.com"],"preservePlugins":true,
                 "rules":[{"ruleId":1,"path":"/api/","type":"PROXY","upstream":"web","requireKey":true}]}"""))
                .as("与旧字段混用").hasStatus(422);
    }

    /**
     * 忘了带 ruleId 就改路径时,规则会变成新规则,原来的访问密钥随旧规则删除,新路径直接公开。
     * 所以不保存,要求调用方说明是改路径还是新规则。
     */
    @Test
    void renamingAProtectedRuleWithoutItsIdIsRejected() {
        put(alice, SITES + "1/rules/1/plugins/key-auth", "{\"mode\":\"OVERRIDE\",\"config\":{}}");
        String site = """
                {"name":"订单","domains":["api.example.com"],"preservePlugins":true,
                 "rules":[%s,{"path":"/orders/","type":"PROXY","upstream":"web"}]}""";
        String before = kong.config;
        int loads = kong.loads;

        assertThat(put(alice, SITES + "1", site.formatted("{\"path\":\"/v2/\",\"type\":\"PROXY\",\"upstream\":\"web\"}")))
                .hasStatus(409).bodyJson().isLenientlyEqualTo("""
                        {"errorCode":"CONFLICT","details":{"removedRuleIds":[1],"newPaths":["/v2/"]}}""");
        assertThat(kong.loads).isEqualTo(loads);
        assertThat(kong.config).isEqualTo(before);

        assertThat(put(alice, SITES + "1", site.formatted(
                "{\"ruleId\":1,\"path\":\"/v2/\",\"type\":\"PROXY\",\"upstream\":\"web\"}"))).as("带上编号").hasStatusOk();
        assertThat(kong.config).contains("- /v2/", "name: key-auth");

        assertThat(put(alice, SITES + "1", site.formatted(
                "{\"path\":\"/v3/\",\"type\":\"PROXY\",\"upstream\":\"web\",\"initialPlugins\":{}}")))
                .as("说明是没有插件的新规则").hasStatusOk();
        assertThat(kong.config).contains("- /v3/").doesNotContain("name: key-auth");
    }

    /**
     * 只删除规则,或者删除的规则没有自己的插件时,不会丢失保护,不需要说明。
     */
    @Test
    void removingRulesOrReplacingUnprotectedOnesIsAllowed() {
        put(alice, SITES + "1/rules/1/plugins/key-auth", "{\"mode\":\"OVERRIDE\",\"config\":{}}");
        String site = "{\"name\":\"订单\",\"domains\":[\"api.example.com\"],\"preservePlugins\":true,\"rules\":[%s]}";
        String protectedRule = "{\"path\":\"/api/\",\"type\":\"PROXY\",\"upstream\":\"web\"}";
        assertThat(put(alice, SITES + "1", site.formatted(
                protectedRule + ",{\"path\":\"/new/\",\"type\":\"PROXY\",\"upstream\":\"web\"}")))
                .as("被替换的规则没有插件").hasStatusOk();
        assertThat(put(alice, SITES + "1", site.formatted("{\"path\":\"/new/\",\"type\":\"PROXY\",\"upstream\":\"web\"}")))
                .as("只删除规则").hasStatusOk();
        assertThat(count("plugin_configs")).isZero();
    }

    /**
     * 访问密钥不适用于 STATIC 规则,要先删除这项设置才能修改类型。
     */
    @Test
    void ruleCanBecomeStaticOnlyAfterRemovingKeyAuth() {
        put(alice, SITES + "1/rules/1/plugins/key-auth", "{\"mode\":\"OVERRIDE\",\"config\":{}}");
        String toStatic = """
                {"name":"订单","domains":["api.example.com"],"preservePlugins":true,
                 "rules":[{"ruleId":1,"path":"/api/","type":"STATIC"}]}""";
        assertThat(put(alice, SITES + "1", toStatic)).hasStatus(409).bodyJson()
                .isLenientlyEqualTo("{\"errorCode\":\"CONFLICT\",\"details\":{\"ruleId\":1,\"plugin\":\"key-auth\"}}");

        assertThat(callAs(alice, HttpMethod.DELETE, SITES + "1/rules/1/plugins/key-auth", null)).hasStatus(204);
        assertThat(put(alice, SITES + "1", toStatic)).hasStatusOk();
    }

    /**
     * 旧的调用方按原来的全量语义保存三项访问控制:空值表示恢复继承,已有的禁用不变,其他插件不受影响。
     * 返回的旧字段只是本层的覆盖,原样提交回来不会把继承变成覆盖。
     */
    @Test
    void legacyFieldsOnlyTouchTheirOwnOverrides() {
        put(alice, SITES + "1/rules/1/plugins/rate-limiting", "{\"mode\":\"DISABLED\"}");
        put(alice, SITES + "1/rules/1/plugins/cors", "{\"mode\":\"OVERRIDE\",\"config\":{\"origins\":[\"*\"]}}");
        put(alice, SITES + "1/plugins/key-auth", "{\"mode\":\"OVERRIDE\",\"config\":{}}");
        put(alice, SITES + "1/rules/2/plugins/rate-limiting", rateLimit("{\"minute\":60}"));

        String echoed = text(callAs(alice, HttpMethod.GET, SITES + "1", null));
        assertThat(JsonPath.<Boolean>read(echoed, "$.data.rules[0].requireKey")).as("继承来的鉴权不显示").isFalse();
        assertThat(put(alice, SITES + "1", """
                {"name":"订单","domains":["api.example.com"],"ipDeny":["192.0.2.1"],
                 "rules":[{"path":"/api/","type":"PROXY","upstream":"web","requireKey":false},
                          {"path":"/orders/","type":"PROXY","upstream":"web"},{"path":"/public/","type":"STATIC"}]}"""))
                .hasStatusOk().bodyJson().isLenientlyEqualTo("""
                        {"data":{"ipAllow":[],"ipDeny":["192.0.2.1"],"rules":[{"requireKey":false},{"requireKey":false},{}]}}""");
        assertThat(jdbc.sql("select concat_ws(' ', scope_type, rule_id, plugin_name, mode) from plugin_configs order by id")
                .query(String.class).list()).containsExactly(
                "RULE 1 rate-limiting DISABLED", "RULE 1 cors OVERRIDE", "SITE key-auth OVERRIDE",
                "SITE ip-restriction OVERRIDE");
    }

    // ---------- 预览 ----------

    /**
     * 统计全部规则,列表最多 20 条,放宽限制的排在前面。预览不保存、不下发。
     */
    @Test
    void previewCountsEveryRuleAndListsRelaxedFirst() {
        String rules = IntStream.range(0, 25)
                .mapToObj(i -> "{\"path\":\"/p" + i + "/\",\"type\":\"PROXY\",\"upstream\":\"web\"}")
                .collect(Collectors.joining(","));
        call(HttpMethod.POST, "/api/v1/sites", "{\"name\":\"多\",\"domains\":[\"many.example.com\"],\"rules\":[" + rules + "]}");
        for (int rule = 25; rule <= 28; rule++) {
            put(KEY, SITES + "2/rules/" + rule + "/plugins/rate-limiting", rateLimit("{\"second\":10}"));
        }
        int loads = kong.loads;
        int configs = count("plugin_configs");

        MvcTestResult preview = call(HttpMethod.POST, "/api/v1/global/plugins/rate-limiting/preview",
                "{\"mode\":\"OVERRIDE\",\"config\":{\"second\":100},\"enforced\":true}");

        assertThat(preview).hasStatusOk().bodyJson().isLenientlyEqualTo("""
                {"data":{"affectedSiteCount":2,"affectedRuleCount":28,"relaxedRuleCount":4,"reviewRuleCount":0,
                         "truncated":true}}""");
        String body = text(preview);
        assertThat(JsonPath.<List<Integer>>read(body, "$.data.changes[*].ruleId")).hasSize(20)
                .startsWith(25, 26, 27, 28);
        assertThat(JsonPath.<List<String>>read(body, "$.data.changes[0].plugins[*].impact")).containsExactly("RELAXED");
        assertThat(JsonPath.<List<String>>read(body, "$.data.changes[4].plugins[*].impact")).containsExactly("TIGHTENED");
        assertThat(kong.loads).isEqualTo(loads);
        assertThat(count("plugin_configs")).isEqualTo(configs);
    }

    /**
     * 删除站点的访问密钥:鉴权关闭,限流改为按 IP 计数,HTTP 改为跳转。
     */
    @Test
    void previewShowsDerivedChanges() {
        put(alice, SITES + "1/plugins/key-auth", "{\"mode\":\"OVERRIDE\",\"config\":{}}");
        put(alice, SITES + "1/plugins/rate-limiting", rateLimit("{\"second\":10}"));

        assertThat(callAs(alice, HttpMethod.POST, SITES + "1/plugins/key-auth/preview", "{\"mode\":\"INHERIT\"}"))
                .hasStatusOk().bodyJson().isLenientlyEqualTo("""
                        {"data":{"affectedSiteCount":1,"affectedRuleCount":2,"relaxedRuleCount":2,"truncated":false,
                         "changes":[{"ruleId":1,"path":"/api/","relaxed":true,"rateLimitByBefore":"KEY",
                                     "rateLimitByAfter":"IP","httpRedirectStatusBefore":426,"httpRedirectStatusAfter":308,
                                     "plugins":[{"name":"key-auth","impact":"RELAXED",
                                                 "before":{"enabled":true,"source":"SITE"},
                                                 "after":{"enabled":false,"source":"NONE"}}]},
                                    {"ruleId":2}]}}""");
        assertThat(callAs(alice, HttpMethod.POST, SITES + "1/rules/1/plugins/ip-restriction/preview",
                "{\"mode\":\"OVERRIDE\",\"config\":{\"allow\":[\"10.0.0.0/8\"]}}")).hasStatusOk().bodyJson()
                .isLenientlyEqualTo("{\"data\":{\"affectedRuleCount\":1,\"relaxedRuleCount\":0,"
                        + "\"changes\":[{\"plugins\":[{\"impact\":\"TIGHTENED\"}]}]}}");
        assertThat(callAs(alice, HttpMethod.POST, "/api/v1/global/plugins/key-auth/preview", "{\"mode\":\"INHERIT\"}"))
                .hasStatus(403);
    }
}
