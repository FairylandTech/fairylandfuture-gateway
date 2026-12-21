package com.fairylandfuture.gateway.domain.model.plugin.valueobject;

import com.fairylandfuture.gateway.common.enums.PluginMode;
import com.fairylandfuture.gateway.common.enums.PluginScope;
import com.fairylandfuture.gateway.common.enums.SiteRuleType;
import com.fairylandfuture.gateway.common.exception.DomainException;
import com.fairylandfuture.gateway.domain.model.plugin.PluginConfigDomain;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PluginConfigTest {

    private static Map<String, Object> withNull(String field) {
        Map<String, Object> input = new HashMap<>();
        input.put(field, null);
        return input;
    }

    private static PluginConfig parse(String plugin, PluginScope scope, Map<String, ?> input) {
        return PluginCatalog.get(plugin).parse(scope, input);
    }

    /**
     * 省略 allow 表示继承,[] 表示清除;显式的 null 拒绝。经过 toMap 后仍然能区分。
     */
    @Test
    void ipRestrictionKeepsWhetherAllowWasGiven() {
        var inherit = (IpRestrictionConfig) parse("ip-restriction", PluginScope.RULE, Map.of("deny", List.of("192.0.2.1")));
        var cleared = (IpRestrictionConfig) parse("ip-restriction", PluginScope.RULE,
                Map.of("allow", List.of(), "deny", List.of(" 192.0.2.1 ", "192.0.2.1")));
        assertThat(inherit.toMap()).containsOnlyKeys("deny");
        assertThat(cleared.toMap()).isEqualTo(Map.of("allow", List.of(), "deny", List.of("192.0.2.1")));
        assertThat(IpRestrictionConfig.parse(cleared.toMap()).toMap()).isEqualTo(cleared.toMap());

        assertThatThrownBy(() -> IpRestrictionConfig.parse(withNull("allow")))
                .isInstanceOf(DomainException.class).hasMessageContaining("不能为 null")
                .extracting("details").isEqualTo(Map.of("plugin", "ip-restriction", "field", "allow"));
        assertThatThrownBy(() -> IpRestrictionConfig.parse(Map.of()))
                .hasMessageContaining("至少填写一个");
        assertThatThrownBy(() -> IpRestrictionConfig.parse(Map.of("deny", List.of("bad"))))
                .hasMessageContaining("格式不正确");
    }

    @Test
    void ipListsHaveLimitBeforeDeduplication() {
        List<String> same = IntStream.range(0, 201).mapToObj(i -> "192.0.2.1").toList();
        assertThat(IpRestrictionConfig.parse(Map.of("deny", same.subList(0, 200))).getDeny()).hasSize(1);
        assertThatThrownBy(() -> IpRestrictionConfig.parse(Map.of("deny", same))).hasMessageContaining("最多 200 项");
    }

    @Test
    void globalIpRestrictionOnlyHasDeny() {
        assertThat(parse("ip-restriction", PluginScope.GLOBAL, Map.of("deny", List.of("192.0.2.1")))).isNotNull();
        assertThatThrownBy(() -> parse("ip-restriction", PluginScope.GLOBAL, Map.of("allow", List.of("192.0.2.1"))))
                .hasMessageContaining("只能设置不为空的 deny");
        assertThatThrownBy(() -> parse("ip-restriction", PluginScope.GLOBAL, Map.of("deny", List.of())))
                .hasMessageContaining("只能设置不为空的 deny");
    }

    @Test
    void rejectsUnknownFieldsAndWrongTypes() {
        assertThatThrownBy(() -> parse("rate-limiting", PluginScope.SITE, Map.of("day", 5)))
                .hasMessage("插件 rate-limiting 的 day 不是这个插件的字段");
        assertThatThrownBy(() -> parse("rate-limiting", PluginScope.SITE, Map.of("second", "5")))
                .hasMessageContaining("应为整数");
        assertThatThrownBy(() -> parse("rate-limiting", PluginScope.SITE, Map.of("second", 1.5)))
                .hasMessageContaining("应为整数");
        assertThatThrownBy(() -> parse("key-auth", PluginScope.SITE, Map.of("key_names", List.of("apikey"))))
                .as("请求头由网关固定").hasMessageContaining("不是这个插件的字段");
        assertThat(parse("rate-limiting", PluginScope.SITE, Map.of("second", new BigDecimal("50.0"))).toMap())
                .as("读回的 50.0 与 50 相同").isEqualTo(Map.of("second", 50));
    }

    @Test
    void corsValidatesOriginsAndCredentials() {
        var cors = (CorsConfig) parse("cors", PluginScope.RULE, Map.of(
                "origins", List.of("HTTPS://App.Example.com", "http://localhost:5173"),
                "methods", List.of("get", "POST"), "credentials", true, "maxAge", 600));
        assertThat(cors.toMap()).isEqualTo(Map.of("origins", List.of("https://app.example.com", "http://localhost:5173"),
                "methods", List.of("GET", "POST"), "credentials", true, "maxAge", 600));
        assertThat(((CorsConfig) parse("cors", PluginScope.RULE, Map.of("origins", List.of("*")))).allowsAnyOrigin())
                .isTrue();

        assertThatThrownBy(() -> parse("cors", PluginScope.RULE, Map.of("origins", List.of("*"), "credentials", true)))
                .hasMessageContaining("不能是 *");
        assertThatThrownBy(() -> parse("cors", PluginScope.RULE, Map.of("origins", List.of())))
                .hasMessageContaining("必须填写");
        assertThatThrownBy(() -> parse("cors", PluginScope.RULE, Map.of("origins", List.of("*", "https://a.example"))))
                .hasMessageContaining("不能再有其他来源");
        assertThatThrownBy(() -> parse("cors", PluginScope.RULE, Map.of("methods", List.of("GET"))))
                .hasMessageContaining("origins");
        assertThatThrownBy(() -> parse("cors", PluginScope.RULE, Map.of("origins", List.of("https://x.example"),
                "methods", List.of("FETCH")))).hasMessageContaining("methods");
        assertThatThrownBy(() -> parse("cors", PluginScope.RULE, Map.of("origins", List.of("https://x.example"),
                "headers", List.of("X Bad")))).hasMessageContaining("headers");
    }

    /**
     * 浏览器发出的来源不带默认端口和多余的 0。只有一个来源时 Kong 原样返回填写的值,不一致时浏览器会拒绝。
     */
    @Test
    void corsOriginsAreWrittenLikeBrowsersSendThem() {
        var cors = (CorsConfig) parse("cors", PluginScope.RULE, Map.of("origins", List.of("https://a.example:443",
                "http://b.example:80", "https://c.example:80", "http://d.example:443", "https://e.example:08443",
                "https://a.example")));
        assertThat(cors.getOrigins()).containsExactly("https://a.example", "http://b.example", "https://c.example:80",
                "http://d.example:443", "https://e.example:8443");
    }

    @ParameterizedTest
    @ValueSource(strings = {"https://*.example.com", "https://example.com/", "example.com", "https://a.example:0",
            "https://a.example:70000", "https://a.(b).example", "ftp://a.example"})
    void corsOnlyAcceptsExactOrigins(String origin) {
        assertThatThrownBy(() -> parse("cors", PluginScope.SITE, Map.of("origins", List.of(origin))))
                .isInstanceOf(DomainException.class).hasMessageContaining("完整的来源");
    }

    @Test
    void requestSizeHasUnitAndUpperLimit() {
        var size = (RequestSizeConfig) parse("request-size-limiting", PluginScope.GLOBAL,
                Map.of("allowedPayloadSize", 10));
        assertThat(size.unit()).isEqualTo("megabytes");
        assertThat(size.bytes()).isEqualTo(10L * 1024 * 1024);
        assertThat(size.toMap()).isEqualTo(Map.of("allowedPayloadSize", 10));
        assertThat(((RequestSizeConfig) parse("request-size-limiting", PluginScope.SITE,
                Map.of("allowedPayloadSize", 1024, "sizeUnit", "megabytes"))).bytes()).isEqualTo(RequestSizeConfig.MAX_BYTES);

        assertThatThrownBy(() -> parse("request-size-limiting", PluginScope.SITE,
                Map.of("allowedPayloadSize", 1025))).hasMessageContaining("最大 1024 megabytes");
        assertThatThrownBy(() -> parse("request-size-limiting", PluginScope.SITE,
                Map.of("allowedPayloadSize", 1, "sizeUnit", "gigabytes"))).hasMessageContaining("sizeUnit");
        assertThatThrownBy(() -> parse("request-size-limiting", PluginScope.SITE, Map.of()))
                .hasMessageContaining("必须填写");
    }

    @Test
    void configureChecksScopeModeAndRuleType() {
        PluginDefinition keyAuth = PluginCatalog.get("key-auth");
        PluginTarget rule = PluginTarget.rule(1, 2);
        assertThatThrownBy(() -> PluginConfigDomain.configure(keyAuth, PluginTarget.global(), null,
                PluginMode.OVERRIDE, Map.of(), false)).hasMessage("插件 key-auth 不能设置在全局上");
        assertThatThrownBy(() -> PluginConfigDomain.configure(keyAuth, rule, SiteRuleType.STATIC,
                PluginMode.OVERRIDE, Map.of(), false)).hasMessage("插件 key-auth 不适用于 STATIC 规则");
        assertThatThrownBy(() -> PluginConfigDomain.configure(keyAuth, rule, SiteRuleType.PROXY,
                PluginMode.INHERIT, null, false)).hasMessageContaining("恢复继承请删除");
        assertThatThrownBy(() -> PluginConfigDomain.configure(keyAuth, rule, SiteRuleType.PROXY,
                PluginMode.DISABLED, Map.of(), false)).hasMessageContaining("DISABLED 不能填写 config");
        assertThatThrownBy(() -> PluginConfigDomain.configure(keyAuth, rule, SiteRuleType.PROXY,
                PluginMode.OVERRIDE, null, false)).hasMessageContaining("OVERRIDE 必须填写 config");
        assertThatThrownBy(() -> PluginConfigDomain.configure(keyAuth, rule, SiteRuleType.PROXY,
                PluginMode.OVERRIDE, Map.of(), true)).hasMessageContaining("只有全局的设置可以强制");
        assertThatThrownBy(() -> PluginConfigDomain.configure(PluginCatalog.get("rate-limiting"),
                PluginTarget.global(), null, PluginMode.DISABLED, null, false)).hasMessageContaining("全局只能设置 OVERRIDE");
        assertThat(PluginConfigDomain.configure(keyAuth, rule, SiteRuleType.PROXY, PluginMode.DISABLED, null, false)
                .getConfig()).isNull();
    }
}
