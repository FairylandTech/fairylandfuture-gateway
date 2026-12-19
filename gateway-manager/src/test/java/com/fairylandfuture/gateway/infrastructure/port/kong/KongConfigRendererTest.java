package com.fairylandfuture.gateway.infrastructure.port.kong;

import com.fairylandfuture.gateway.common.enums.PluginMode;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.IssuedCertificate;
import com.fairylandfuture.gateway.domain.model.plugin.PluginConfigDomain;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.PluginCatalog;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.PluginSnapshot;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.PluginTarget;
import com.fairylandfuture.gateway.domain.model.proxy.valueobject.ProxyConfiguration;
import com.fairylandfuture.gateway.domain.model.site.SiteDomain;
import com.fairylandfuture.gateway.domain.model.site.valueobject.AdminHost;
import com.fairylandfuture.gateway.domain.model.site.valueobject.DomainName;
import com.fairylandfuture.gateway.domain.model.site.valueobject.RulePath;
import com.fairylandfuture.gateway.domain.model.site.valueobject.SiteAccessKey;
import com.fairylandfuture.gateway.domain.model.site.valueobject.SiteKeySecret;
import com.fairylandfuture.gateway.domain.model.site.valueobject.SiteRule;
import com.fairylandfuture.gateway.domain.model.upstream.UpstreamDomain;
import com.fairylandfuture.gateway.domain.model.upstream.valueobject.Target;
import com.fairylandfuture.gateway.domain.service.PluginResolver;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.yaml.snakeyaml.Yaml;

import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class KongConfigRendererTest {

    private static final AdminHost NO_ADMIN = new AdminHost(null, null);

    private final KongConfigRenderer renderer = new KongConfigRenderer();

    /**
     * 没有编号的规则按顺序编为 1、2、3……
     */
    private static SiteDomain site(long id, boolean forceHttps, List<String> domains, SiteRule... rules) {
        return SiteDomain.builder().id(id).name("a").ownerId(1).ownerName("admin").domains(DomainName.parseAll(domains))
                .forceHttps(forceHttps).rules(numbered(rules)).build();
    }

    private static List<SiteRule> numbered(SiteRule... rules) {
        return IntStream.range(0, rules.length)
                .mapToObj(i -> rules[i].getId() == null ? rules[i].withId(i + 1L) : rules[i]).toList();
    }

    private String render(List<UpstreamDomain> upstreams, List<SiteDomain> sites, List<IssuedCertificate> certificates,
                          AdminHost admin) {
        return render(sites, List.of(), certificates, admin, upstreams);
    }

    /**
     * 插件设置先经过 PluginResolver,与实际发布时相同。
     */
    private String render(List<SiteDomain> sites, List<SiteAccessKey> keys, List<IssuedCertificate> certificates,
                          AdminHost admin, List<UpstreamDomain> upstreams, PluginConfigDomain... plugins) {
        return renderer.render(new ProxyConfiguration(upstreams, sites,
                new PluginResolver().resolveAll(PluginSnapshot.of(List.of(plugins)), sites), keys, certificates, admin));
    }

    static PluginConfigDomain override(PluginTarget target, String plugin, Map<String, ?> config) {
        return PluginConfigDomain.builder().pluginName(plugin).target(target).mode(PluginMode.OVERRIDE)
                .config(PluginCatalog.get(plugin).parse(target.getScope(), config)).build();
    }

    @Test
    void rendersCompleteConfig() {
        var upstream = UpstreamDomain.builder().id(3L).name("order-api")
                .targets(List.of(new Target("backend", 8080), new Target("10.0.0.5", 80))).build();
        var site = site(12, true, List.of("example.com", "www.example.com"),
                SiteRule.proxy(RulePath.parse("/api/"), 3, "order-api", false),
                SiteRule.proxy(RulePath.parse("/ws"), 3, "order-api", true));

        var certificate = new IssuedCertificate("example.com", "CERT\nCHAIN\n", "KEY\n");

        String yaml = render(List.of(upstream), List.of(site), List.of(certificate), NO_ADMIN);

        assertThat(yaml).isEqualTo("""
                _format_version: '3.0'
                upstreams:
                - name: up-3
                  targets:
                  - target: backend:8080
                  - target: 10.0.0.5:80
                services:
                - name: acme-challenge
                  url: http://manager:8080
                  routes:
                  - name: acme-challenge
                    hosts:
                    - example.com
                    - www.example.com
                    paths:
                    - /.well-known/acme-challenge/
                    protocols:
                    - http
                    - https
                    strip_path: false
                - name: site-12-r1
                  host: up-3
                  protocol: http
                  connect_timeout: 5000
                  read_timeout: 60000
                  write_timeout: 60000
                  routes:
                  - name: site-12-r1-example.com
                    hosts:
                    - example.com
                    paths:
                    - /api/
                    protocols:
                    - https
                    https_redirect_status_code: 308
                    strip_path: false
                    preserve_host: true
                  - name: site-12-r1-www.example.com
                    hosts:
                    - www.example.com
                    paths:
                    - /api/
                    protocols:
                    - http
                    - https
                    strip_path: false
                    preserve_host: true
                - name: site-12-r2
                  host: up-3
                  protocol: http
                  connect_timeout: 5000
                  read_timeout: 3600000
                  write_timeout: 3600000
                  routes:
                  - name: site-12-r2-example.com
                    hosts:
                    - example.com
                    paths:
                    - ~/ws$
                    - /ws/
                    protocols:
                    - https
                    https_redirect_status_code: 308
                    strip_path: false
                    preserve_host: true
                  - name: site-12-r2-www.example.com
                    hosts:
                    - www.example.com
                    paths:
                    - ~/ws$
                    - /ws/
                    protocols:
                    - http
                    - https
                    strip_path: false
                    preserve_host: true
                certificates:
                - id: 5ababd60-3b22-3803-82dd-8d83498e5172
                  cert: |
                    CERT
                    CHAIN
                  key: |
                    KEY
                  snis:
                  - name: example.com
                """);
    }

    @Test
    void keepsHttpWhenHttpsIsNotForced() {
        var site = site(1, false, List.of("example.com"), SiteRule.proxy(RulePath.parse("/"), 3, "a", false));
        String yaml = render(List.of(), List.of(site), List.of(new IssuedCertificate("example.com", "C", "K")), NO_ADMIN);
        assertThat(yaml).contains("certificates:").doesNotContain("https_redirect_status_code");
    }

    @Test
    void rendersStaticRules() {
        var site = site(12, true, List.of("example.com"),
                SiteRule.staticFiles(RulePath.parse("/"), true),
                SiteRule.staticFiles(RulePath.parse("/docs/"), false));
        assertThat(render(List.of(), List.of(site), List.of(), NO_ADMIN)).contains("""
                - name: site-12-r1
                  url: http://static:8080/spa/12/
                  connect_timeout: 5000
                """, """
                - name: site-12-r2
                  url: http://static:8080/plain/12/
                  connect_timeout: 5000
                """);
    }

    /**
     * 规则写不写末尾的 / 结果相同:去掉前缀后查找文件,缺少末尾的 / 时跳转。
     */
    @ParameterizedTest
    @ValueSource(strings = {"/v1.0/docs", "/v1.0/docs/"})
    void stripsPrefixOfStaticRules(String path) {
        var site = site(12, true, List.of("example.com"), SiteRule.staticFiles(RulePath.parse(path), false));
        String yaml = render(List.of(site), List.of(), List.of(), NO_ADMIN, List.of(),
                override(PluginTarget.site(12), "ip-restriction", Map.of("allow", List.of("10.0.0.0/8"))),
                override(PluginTarget.rule(12, 1), "rate-limiting", Map.of("second", 5)));
        assertThat(yaml).contains("""
                - name: site-12-r1
                  url: http://static:8080/plain/12/
                  connect_timeout: 5000
                  read_timeout: 60000
                  write_timeout: 60000
                  routes:
                  - name: site-12-r1-example.com
                    hosts:
                    - example.com
                    paths:
                    - /v1.0/docs/
                    protocols:
                    - http
                    - https
                    strip_path: true
                """, """
                - name: site-12-r1-slash
                  url: http://static:8080/slash
                  connect_timeout: 5000
                  read_timeout: 60000
                  write_timeout: 60000
                  routes:
                  - name: site-12-r1-slash-example.com
                    hosts:
                    - example.com
                    paths:
                    - ~/v1\\.0/docs$
                    protocols:
                    - http
                    - https
                    strip_path: false
                """);
        assertThat(yaml.split("name: ip-restriction", -1)).as("跳转也受黑白名单限制").hasSize(3);
        assertThat(yaml.split("name: rate-limiting", -1)).as("跳转不计入限流").hasSize(2);
    }

    @Test
    void keepsPrefixOfOldStaticRules() {
        var site = site(12, true, List.of("example.com"),
                SiteRule.staticFiles(RulePath.parse("/docs/"), false).withStripPrefix(false),
                SiteRule.staticFiles(RulePath.parse("/old"), false).withStripPrefix(false));
        assertThat(paths(site)).containsExactly(
                "site-12-r1 strip=false [/docs/]", "site-12-r2 strip=false [~/old$, /old/]");
    }

    /**
     * 只差末尾 / 的两条规则,各自只匹配自己的写法,不会有两条相同的路由。
     */
    @Test
    void rulesThatDifferOnlyInTrailingSlashDoNotOverlap() {
        var site = site(12, true, List.of("example.com"),
                SiteRule.proxy(RulePath.parse("/a"), 3, "a", false),
                SiteRule.staticFiles(RulePath.parse("/a/"), false),
                SiteRule.staticFiles(RulePath.parse("/b"), false),
                SiteRule.proxy(RulePath.parse("/b/"), 3, "a", false),
                SiteRule.staticFiles(RulePath.parse("/c"), false),
                SiteRule.staticFiles(RulePath.parse("/c/"), true),
                SiteRule.staticFiles(RulePath.parse("/"), true));
        assertThat(paths(site)).containsExactly(
                "site-12-r1 strip=false [~/a$]", "site-12-r2 strip=true [/a/]",
                "site-12-r3-slash strip=false [~/b$]", "site-12-r4 strip=false [/b/]",
                "site-12-r5-slash strip=false [~/c$]", "site-12-r6 strip=true [/c/]",
                "site-12-r7 strip=false [/]");
    }

    /**
     * 没有域名的路由会匹配所有网站的请求。
     */
    @Test
    void siteWithoutDomainsHasNoRoutes() {
        var site = site(12, true, List.of(), SiteRule.staticFiles(RulePath.parse("/"), true));
        assertThat(render(List.of(), List.of(site), List.of(), NO_ADMIN)).isEqualTo("_format_version: '3.0'\n");
    }

    /**
     * 服务名用规则的编号,不用顺序:调整顺序后服务名不变,Kong 的限流计数不会清零。
     */
    @Test
    void namesServicesByRuleId() {
        SiteRule api = SiteRule.proxy(RulePath.parse("/api/"), 3, "a", false).withId(7L);
        SiteRule docs = SiteRule.staticFiles(RulePath.parse("/docs"), false).withId(3L);
        assertThat(paths(site(12, true, List.of("example.com"), api, docs))).containsExactly(
                "site-12-r7 strip=false [/api/]", "site-12-r3 strip=true [/docs/]",
                "site-12-r3-slash strip=false [~/docs$]");
        assertThat(paths(site(12, true, List.of("example.com"), docs, api))).containsExactly(
                "site-12-r3 strip=true [/docs/]", "site-12-r3-slash strip=false [~/docs$]",
                "site-12-r7 strip=false [/api/]");
        assertThat(render(List.of(), List.of(site(12, true, List.of("example.com"), docs, api)), List.of(), NO_ADMIN))
                .contains("- name: site-12-r3-example.com", "- name: site-12-r3-slash-example.com",
                        "- name: site-12-r7-example.com");
    }

    @Test
    void rulesMustBeSavedBeforeRendering() {
        var site = SiteDomain.builder().id(12L).name("a").ownerId(1).domains(DomainName.parseAll(List.of("example.com")))
                .forceHttps(true).rules(List.of(SiteRule.staticFiles(RulePath.parse("/"), false))).build();
        assertThatThrownBy(() -> renderer.render(
                new ProxyConfiguration(List.of(), List.of(site), Map.of(), List.of(), List.of(), NO_ADMIN)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("规则还没有保存");
    }

    /**
     * 每条路由的“服务名 strip=是否去掉前缀 路径”。
     */
    private List<String> paths(SiteDomain site) {
        Map<String, List<Map<String, Object>>> config =
                new Yaml().load(render(List.of(), List.of(site), List.of(), NO_ADMIN));
        return config.get("services").stream().filter(service -> !service.get("name").equals("acme-challenge"))
                .map(service -> {
                    Map<?, ?> route = (Map<?, ?>) ((List<?>) service.get("routes")).getFirst();
                    return service.get("name") + " strip=" + route.get("strip_path") + " " + route.get("paths");
                }).toList();
    }

    @Test
    void rendersReadTimeout() {
        var site = site(12, true, List.of("example.com"),
                SiteRule.proxy(RulePath.parse("/upgrade/"), 3, "a", false).withReadTimeout(360),
                SiteRule.proxy(RulePath.parse("/ws/"), 3, "a", true).withReadTimeout(120),
                SiteRule.proxy(RulePath.parse("/"), 3, "a", false));
        assertThat(render(List.of(), List.of(site), List.of(), NO_ADMIN)).contains("""
                - name: site-12-r1
                  host: up-3
                  protocol: http
                  retries: 0
                  connect_timeout: 5000
                  read_timeout: 360000
                  write_timeout: 60000
                """, """
                  retries: 0
                  connect_timeout: 5000
                  read_timeout: 120000
                  write_timeout: 3600000
                """, """
                - name: site-12-r3
                  host: up-3
                  protocol: http
                  connect_timeout: 5000
                  read_timeout: 60000
                """);
    }

    @Test
    void rendersProtection() {
        var site = site(12, true, List.of("example.com"), SiteRule.staticFiles(RulePath.parse("/"), false),
                SiteRule.proxy(RulePath.parse("/api/"), 3, "a", false));
        var key = new SiteAccessKey(7, 12, new SiteKeySecret("gsk_secret"));
        String yaml = render(List.of(site), List.of(key), List.of(new IssuedCertificate("example.com", "C", "K")),
                NO_ADMIN, List.of(),
                override(PluginTarget.site(12), "ip-restriction",
                        Map.of("allow", List.of("10.0.0.0/8"), "deny", List.of("10.0.0.9", "2001:db8::/32"))),
                override(PluginTarget.rule(12, 1), "rate-limiting", Map.of("minute", 60)),
                override(PluginTarget.rule(12, 2), "key-auth", Map.of()),
                override(PluginTarget.rule(12, 2), "rate-limiting", Map.of("second", 5, "hour", 1000)));

        assertThat(yaml).contains("""
                    https_redirect_status_code: 308
                    strip_path: false
                    preserve_host: true
                  plugins:
                  - name: ip-restriction
                    config:
                      allow:
                      - 10.0.0.0/8
                      deny:
                      - 10.0.0.9
                      - 2001:db8::/32
                  - name: rate-limiting
                    config:
                      minute: 60
                      limit_by: ip
                      policy: local
                """, """
                    https_redirect_status_code: 426
                    strip_path: false
                    preserve_host: true
                  plugins:
                  - name: ip-restriction
                    config:
                      allow:
                      - 10.0.0.0/8
                      deny:
                      - 10.0.0.9
                      - 2001:db8::/32
                  - name: key-auth
                    config:
                      key_names:
                      - X-API-Key
                      key_in_query: false
                      hide_credentials: true
                  - name: acl
                    config:
                      allow:
                      - site-12
                      hide_groups_header: true
                  - name: rate-limiting
                    config:
                      second: 5
                      hour: 1000
                      limit_by: consumer
                      policy: local
                consumers:
                - username: site-12-key-7
                  keyauth_credentials:
                  - key: gsk_secret
                  acls:
                  - group: site-12
                certificates:
                """);
        // 证书验证不受黑白名单影响
        assertThat(yaml.substring(yaml.indexOf("acme-challenge"), yaml.indexOf("site-12-r1"))).doesNotContain("plugins");
    }

    /**
     * 继承来的访问密钥与规则自己设置的相同:只接受本站点的组,按密钥限流,HTTP 返回 426。
     * 全局的黑名单合并在站点的前面。全局设置不影响证书验证。
     */
    @Test
    void rendersInheritedPlugins() {
        var site = site(12, true, List.of("example.com"), SiteRule.proxy(RulePath.parse("/api/"), 3, "a", false),
                SiteRule.staticFiles(RulePath.parse("/docs"), false));
        String yaml = render(List.of(site), List.of(), List.of(new IssuedCertificate("example.com", "C", "K")),
                NO_ADMIN, List.of(),
                override(PluginTarget.global(), "ip-restriction", Map.of("deny", List.of("198.51.100.0/24"))),
                override(PluginTarget.global(), "rate-limiting", Map.of("minute", 600)),
                override(PluginTarget.site(12), "ip-restriction", Map.of("deny", List.of("203.0.113.9"))),
                override(PluginTarget.site(12), "key-auth", Map.of()));
        assertThat(yaml).contains("""
                    https_redirect_status_code: 426
                    strip_path: false
                    preserve_host: true
                  plugins:
                  - name: ip-restriction
                    config:
                      deny:
                      - 198.51.100.0/24
                      - 203.0.113.9
                  - name: key-auth
                    config:
                      key_names:
                      - X-API-Key
                      key_in_query: false
                      hide_credentials: true
                  - name: acl
                    config:
                      allow:
                      - site-12
                      hide_groups_header: true
                  - name: rate-limiting
                    config:
                      minute: 600
                      limit_by: consumer
                      policy: local
                """);
        String docs = yaml.substring(yaml.indexOf("- name: site-12-r2\n"), yaml.indexOf("- name: site-12-r2-slash\n"));
        assertThat(docs).as("静态规则不适用访问密钥").contains("https_redirect_status_code: 308", "limit_by: ip")
                .doesNotContain("key-auth");
        String slash = yaml.substring(yaml.indexOf("- name: site-12-r2-slash\n"));
        assertThat(slash).contains("name: ip-restriction").doesNotContain("rate-limiting");
        assertThat(yaml.substring(0, yaml.indexOf("- name: site-12-r1"))).doesNotContain("plugins");
        assertThat(render(List.of(site), List.of(), List.of(), NO_ADMIN, List.of(),
                override(PluginTarget.site(12), "key-auth", Map.of()))).as("每次相同").isEqualTo(render(List.of(site),
                List.of(), List.of(), NO_ADMIN, List.of(), override(PluginTarget.site(12), "key-auth", Map.of())));
    }

    @Test
    void rendersCorsAndRequestSize() {
        var site = site(12, false, List.of("example.com"), SiteRule.proxy(RulePath.parse("/"), 3, "a", false));
        String yaml = render(List.of(site), List.of(), List.of(), NO_ADMIN, List.of(),
                override(PluginTarget.site(12), "cors", Map.of("origins", List.of("https://app.example.com"),
                        "methods", List.of("GET", "POST"), "headers", List.of("Authorization", "X-API-Key"),
                        "exposedHeaders", List.of("X-Trace-Id"), "credentials", true, "maxAge", 600)),
                override(PluginTarget.global(), "request-size-limiting", Map.of("allowedPayloadSize", 8)),
                override(PluginTarget.rule(12, 1), "rate-limiting", Map.of("second", 5)));
        assertThat(yaml).contains("""
                  plugins:
                  - name: rate-limiting
                    config:
                      second: 5
                      limit_by: ip
                      policy: local
                  - name: cors
                    config:
                      origins:
                      - https://app.example.com
                      methods:
                      - GET
                      - POST
                      headers:
                      - Authorization
                      - X-API-Key
                      exposed_headers:
                      - X-Trace-Id
                      max_age: 600
                      credentials: true
                      preflight_continue: false
                  - name: request-size-limiting
                    config:
                      allowed_payload_size: 8
                      size_unit: megabytes
                """);
    }

    @Test
    void opensAdminApiOnlyWithCertificate() {
        var admin = new AdminHost("admin.example.com", List.of("203.0.113.0/24", "2001:db8::/32"));
        assertThat(render(List.of(), List.of(), List.of(), admin))
                .contains("- admin.example.com").doesNotContain("admin-api");

        String yaml = render(List.of(), List.of(), List.of(new IssuedCertificate("admin.example.com", "C", "K")), admin);
        assertThat(yaml).doesNotContain("admin-page", "admin-web");
        assertThat(yaml).contains("""
                - name: admin-api
                  url: http://manager:8080
                  connect_timeout: 5000
                  read_timeout: 600000
                  write_timeout: 600000
                  routes:
                  - name: admin-api
                    hosts:
                    - admin.example.com
                    paths:
                    - /api/
                    protocols:
                    - https
                    https_redirect_status_code: 426
                    strip_path: false
                    preserve_host: true
                  - name: admin-docs
                    hosts:
                    - admin.example.com
                    paths:
                    - /ui/docs
                    - /ui/api-docs
                    - /ui/swagger-ui/
                    protocols:
                    - https
                    https_redirect_status_code: 308
                    strip_path: false
                    preserve_host: true
                  plugins:
                  - name: ip-restriction
                    config:
                      allow:
                      - 203.0.113.0/24
                      - 2001:db8::/32
                """);
    }

    private static AdminHost admin(String webUrl, String... allow) {
        return new AdminHost("admin.example.com", List.of(allow), webUrl);
    }

    private String renderAdmin(AdminHost admin) {
        return render(List.of(), List.of(), List.of(new IssuedCertificate("admin.example.com", "C", "K")), admin);
    }

    /**
     * 没有单独部署的前端时只开放 API 和 API 文档,manager 不提供页面。
     */
    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", " "})
    void withoutFrontendOnlyApiAndDocsAreOpen(String webUrl) {
        assertThat(renderAdmin(admin(webUrl, "203.0.113.0/24", "2001:db8::/32"))).isEqualTo("""
                _format_version: '3.0'
                services:
                - name: acme-challenge
                  url: http://manager:8080
                  routes:
                  - name: acme-challenge
                    hosts:
                    - admin.example.com
                    paths:
                    - /.well-known/acme-challenge/
                    protocols:
                    - http
                    - https
                    strip_path: false
                - name: admin-api
                  url: http://manager:8080
                  connect_timeout: 5000
                  read_timeout: 600000
                  write_timeout: 600000
                  routes:
                  - name: admin-api
                    hosts:
                    - admin.example.com
                    paths:
                    - /api/
                    protocols:
                    - https
                    https_redirect_status_code: 426
                    strip_path: false
                    preserve_host: true
                  - name: admin-docs
                    hosts:
                    - admin.example.com
                    paths:
                    - /ui/docs
                    - /ui/api-docs
                    - /ui/swagger-ui/
                    protocols:
                    - https
                    https_redirect_status_code: 308
                    strip_path: false
                    preserve_host: true
                  plugins:
                  - name: ip-restriction
                    config:
                      allow:
                      - 203.0.113.0/24
                      - 2001:db8::/32
                certificates:
                - id: c1efb10c-4e4d-3cfe-8470-52db5c1be45c
                  cert: C
                  key: K
                  snis:
                  - name: admin.example.com
                """);
    }

    /**
     * 前端的页面在根路径下,所以除了 /api/、API 文档和证书验证,其他路径都转给前端。
     * 两个服务都有白名单,并且没有 &id001 这样的引用。
     */
    @Test
    void separateFrontendServesPages() {
        AdminHost admin = admin("http://admin-web:8080", "203.0.113.0/24", "2001:db8::/32");
        String yaml = renderAdmin(admin);
        assertThat(yaml).isEqualTo("""
                _format_version: '3.0'
                services:
                - name: acme-challenge
                  url: http://manager:8080
                  routes:
                  - name: acme-challenge
                    hosts:
                    - admin.example.com
                    paths:
                    - /.well-known/acme-challenge/
                    protocols:
                    - http
                    - https
                    strip_path: false
                - name: admin-api
                  url: http://manager:8080
                  connect_timeout: 5000
                  read_timeout: 600000
                  write_timeout: 600000
                  routes:
                  - name: admin-api
                    hosts:
                    - admin.example.com
                    paths:
                    - /api/
                    protocols:
                    - https
                    https_redirect_status_code: 426
                    strip_path: false
                    preserve_host: true
                  - name: admin-docs
                    hosts:
                    - admin.example.com
                    paths:
                    - /ui/docs
                    - /ui/api-docs
                    - /ui/swagger-ui/
                    protocols:
                    - https
                    https_redirect_status_code: 308
                    strip_path: false
                    preserve_host: true
                  plugins:
                  - name: ip-restriction
                    config:
                      allow:
                      - 203.0.113.0/24
                      - 2001:db8::/32
                - name: admin-web
                  url: http://admin-web:8080
                  connect_timeout: 5000
                  read_timeout: 60000
                  write_timeout: 60000
                  routes:
                  - name: admin-page
                    hosts:
                    - admin.example.com
                    paths:
                    - /
                    protocols:
                    - https
                    https_redirect_status_code: 308
                    strip_path: false
                    preserve_host: true
                  plugins:
                  - name: ip-restriction
                    config:
                      allow:
                      - 203.0.113.0/24
                      - 2001:db8::/32
                  retries: 1
                certificates:
                - id: c1efb10c-4e4d-3cfe-8470-52db5c1be45c
                  cert: C
                  key: K
                  snis:
                  - name: admin.example.com
                """);
        assertThat(yaml).doesNotContain("&id", "*id");
        assertThat(renderAdmin(admin)).isEqualTo(yaml);
        assertThat(renderAdmin(admin("http://admin-web:8080"))).contains("name: admin-web").doesNotContain("plugins");
    }

    @Test
    void separateFrontendNeedsCertificate() {
        AdminHost admin = admin("http://admin-web:8080");
        assertThat(render(List.of(), List.of(), List.of(), admin))
                .contains("- admin.example.com").doesNotContain("admin-api", "admin-web", "admin-page", "admin-docs");
        assertThat(render(List.of(), List.of(), List.of(), new AdminHost(null, null, "http://admin-web:8080")))
                .as("没有管理域名时不起作用").isEqualTo(KongConfigRenderer.EMPTY);
    }
}
