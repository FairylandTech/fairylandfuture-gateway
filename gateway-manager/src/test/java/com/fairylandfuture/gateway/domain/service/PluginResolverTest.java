package com.fairylandfuture.gateway.domain.service;

import com.fairylandfuture.gateway.common.enums.PluginMode;
import com.fairylandfuture.gateway.common.enums.PluginSource;
import com.fairylandfuture.gateway.domain.model.plugin.PluginConfigDomain;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.EffectivePlugin;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.PluginCatalog;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.PluginSnapshot;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.PluginTarget;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.RulePlugins;
import com.fairylandfuture.gateway.domain.model.site.valueobject.RulePath;
import com.fairylandfuture.gateway.domain.model.site.valueobject.SiteRule;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

class PluginResolverTest {

    private static final PluginTarget GLOBAL = PluginTarget.global();
    private static final PluginTarget SITE = PluginTarget.site(1);
    private static final SiteRule API = proxy(11, "/api/");
    private static final SiteRule ORDERS = proxy(12, "/orders/");
    private static final SiteRule PUBLIC = proxy(13, "/public/");

    private final PluginResolver resolver = new PluginResolver();

    private static SiteRule proxy(long id, String path) {
        return SiteRule.proxy(RulePath.parse(path), 3, "a", false).withId(id);
    }

    private static PluginTarget rule(SiteRule rule) {
        return PluginTarget.rule(1, rule.getId());
    }

    static PluginConfigDomain override(PluginTarget target, String plugin, Map<String, ?> config) {
        return override(target, plugin, config, false);
    }

    static PluginConfigDomain override(PluginTarget target, String plugin, Map<String, ?> config, boolean enforced) {
        return PluginConfigDomain.builder().pluginName(plugin).target(target).mode(PluginMode.OVERRIDE)
                .config(PluginCatalog.get(plugin).parse(target.getScope(), config)).enforced(enforced).build();
    }

    static PluginConfigDomain disabled(PluginTarget target, String plugin) {
        return PluginConfigDomain.builder().pluginName(plugin).target(target).mode(PluginMode.DISABLED).build();
    }

    private EffectivePlugin resolve(SiteRule rule, String plugin, List<PluginConfigDomain> configs) {
        return resolver.resolve(PluginSnapshot.of(configs), 1, rule).find(plugin).orElseThrow();
    }

    /**
     * “模式 来源 是否启用 配置”。
     */
    private static String describe(EffectivePlugin plugin) {
        return plugin.getMode() + " " + plugin.getSource() + " " + plugin.isEnabled() + " "
                + (plugin.getConfig() == null ? "-" : plugin.getConfig().toMap());
    }

    /**
     * 设计文档里的限流例子:全局每秒 100 次、每分钟 3000 次,站点只设置每秒 50 次。
     */
    @Test
    void rulesInheritTheNearestSetting() {
        var global = override(GLOBAL, "rate-limiting", Map.of("second", 100, "minute", 3000));
        var site = override(SITE, "rate-limiting", Map.of("second", 50));
        var api = override(rule(API), "rate-limiting", Map.of("second", 10));
        var closed = disabled(rule(PUBLIC), "rate-limiting");
        List<PluginConfigDomain> all = List.of(global, site, api, closed);

        assertThat(describe(resolve(API, "rate-limiting", all))).isEqualTo("OVERRIDE RULE true {second=10}");
        assertThat(describe(resolve(ORDERS, "rate-limiting", all))).isEqualTo("INHERIT SITE true {second=50}");
        assertThat(describe(resolve(PUBLIC, "rate-limiting", all))).isEqualTo("DISABLED RULE false -");

        List<PluginConfigDomain> withoutSite = List.of(global, api, closed);
        assertThat(describe(resolve(ORDERS, "rate-limiting", withoutSite)))
                .isEqualTo("INHERIT GLOBAL true {second=100, minute=3000}");
        assertThat(describe(resolve(PUBLIC, "rate-limiting", List.of(global, api))))
                .isEqualTo("INHERIT GLOBAL true {second=100, minute=3000}");
        assertThat(describe(resolve(ORDERS, "rate-limiting", List.of()))).isEqualTo("INHERIT NONE false -");
    }

    @Test
    void disabledSiteStopsInheritanceButRulesCanStillOverride() {
        var global = override(GLOBAL, "rate-limiting", Map.of("second", 100));
        var site = disabled(SITE, "rate-limiting");
        var api = override(rule(API), "rate-limiting", Map.of("minute", 60));
        assertThat(describe(resolve(ORDERS, "rate-limiting", List.of(global, site, api))))
                .isEqualTo("INHERIT SITE false -");
        assertThat(describe(resolve(API, "rate-limiting", List.of(global, site, api))))
                .isEqualTo("OVERRIDE RULE true {minute=60}");
    }

    /**
     * 强制时直接使用全局的整份配置,即使规则原来更严格。
     */
    @Test
    void enforcedGlobalReplacesLowerSettings() {
        var global = override(GLOBAL, "rate-limiting", Map.of("second", 100), true);
        var api = override(rule(API), "rate-limiting", Map.of("second", 10));
        EffectivePlugin plugin = resolve(API, "rate-limiting", List.of(global, api, disabled(SITE, "rate-limiting")));
        assertThat(describe(plugin)).isEqualTo("OVERRIDE GLOBAL true {second=100}");
        assertThat(plugin.isEnforced()).isTrue();
    }

    @Test
    void inapplicablePluginsAreSkipped() {
        var siteKey = override(SITE, "key-auth", Map.of());
        SiteRule docs = SiteRule.staticFiles(RulePath.parse("/docs/"), false).withId(14L);
        RulePlugins staticPlugins = resolver.resolve(PluginSnapshot.of(List.of(siteKey)), 1, docs);
        assertThat(staticPlugins.find("key-auth")).isEmpty();
        assertThat(staticPlugins.requiresKey()).isFalse();
        RulePlugins proxyPlugins = resolver.resolve(PluginSnapshot.of(List.of(siteKey)), 1, API);
        assertThat(proxyPlugins.requiresKey()).isTrue();
        assertThat(proxyPlugins.getPlugins()).extracting(EffectivePlugin::getName)
                .containsExactly("ip-restriction", "key-auth", "rate-limiting", "cors", "request-size-limiting");
    }

    /**
     * 设计文档的例子:全局 deny 198.51.100.0/24,站点 allow 203.0.113.0/24、deny 203.0.113.9。
     */
    @Test
    void ipListsAreResolvedSeparately() {
        var global = override(GLOBAL, "ip-restriction", Map.of("deny", List.of("198.51.100.0/24")));
        var site = override(SITE, "ip-restriction",
                Map.of("allow", List.of("203.0.113.0/24"), "deny", List.of("203.0.113.9")));

        EffectivePlugin inherited = resolve(API, "ip-restriction", List.of(global, site));
        assertThat(describe(inherited))
                .isEqualTo("INHERIT null true {allow=[203.0.113.0/24], deny=[198.51.100.0/24, 203.0.113.9]}");
        assertThat(inherited.getAllowSource()).isEqualTo(PluginSource.SITE);
        assertThat(inherited.getDenySources()).containsExactly(PluginSource.GLOBAL, PluginSource.SITE);

        EffectivePlugin appended = resolve(API, "ip-restriction", List.of(global, site,
                override(rule(API), "ip-restriction", Map.of("deny", List.of("192.0.2.1")))));
        assertThat(appended.getConfig().toMap()).isEqualTo(Map.of("allow", List.of("203.0.113.0/24"),
                "deny", List.of("198.51.100.0/24", "203.0.113.9", "192.0.2.1")));
        assertThat(appended.getDenySources()).containsExactly(PluginSource.GLOBAL, PluginSource.SITE, PluginSource.RULE);
        assertThat(appended.getLocalDeny()).containsExactly("203.0.113.9", "192.0.2.1");
        assertThat(appended.getGlobalDeny()).containsExactly("198.51.100.0/24");

        EffectivePlugin cleared = resolve(API, "ip-restriction", List.of(global, site,
                override(rule(API), "ip-restriction", Map.of("allow", List.of(), "deny", List.of("192.0.2.1")))));
        assertThat(cleared.getConfig().toMap()).isEqualTo(Map.of("allow", List.of(),
                "deny", List.of("198.51.100.0/24", "203.0.113.9", "192.0.2.1")));
        assertThat(cleared.getAllowSource()).isEqualTo(PluginSource.RULE);

        EffectivePlugin closed = resolve(API, "ip-restriction", List.of(global, site, disabled(rule(API), "ip-restriction")));
        assertThat(describe(closed)).isEqualTo("DISABLED null false -");
        assertThat(closed.getAllowSource()).isEqualTo(PluginSource.RULE);
    }

    @Test
    void enforcedGlobalDenySurvivesDisabling() {
        var global = override(GLOBAL, "ip-restriction", Map.of("deny", List.of("198.51.100.0/24")), true);
        EffectivePlugin closed = resolve(API, "ip-restriction", List.of(global, disabled(rule(API), "ip-restriction")));
        assertThat(describe(closed)).isEqualTo("DISABLED null true {allow=[], deny=[198.51.100.0/24]}");
        assertThat(closed.isEnforced()).isTrue();
        assertThat(closed.getLocalDeny()).isEmpty();

        EffectivePlugin appended = resolve(API, "ip-restriction", List.of(global, disabled(SITE, "ip-restriction"),
                override(rule(API), "ip-restriction", Map.of("deny", List.of("192.0.2.1", "198.51.100.0/24")))));
        assertThat(appended.getConfig().toMap()).as("重复的地址只保留第一次出现的")
                .isEqualTo(Map.of("allow", List.of(), "deny", List.of("198.51.100.0/24", "192.0.2.1")));
        assertThat(appended.getLocalDeny()).as("本层的名单单独去重").containsExactly("192.0.2.1", "198.51.100.0/24");
    }

    @Test
    void mergedDenyListCanReachTheLimit() {
        List<PluginConfigDomain> configs = List.of(
                override(GLOBAL, "ip-restriction", Map.of("deny", addresses(1))),
                override(SITE, "ip-restriction", Map.of("deny", addresses(2))),
                override(rule(API), "ip-restriction", Map.of("deny", addresses(3))));
        assertThat(resolver.resolve(PluginSnapshot.of(configs), 1, API).ipAccess().getDeny())
                .hasSize(PluginResolver.MAX_MERGED_DENY);
    }

    private static List<String> addresses(int third) {
        return IntStream.range(0, 200).mapToObj(i -> "10." + third + "." + i + ".1").toList();
    }
}
