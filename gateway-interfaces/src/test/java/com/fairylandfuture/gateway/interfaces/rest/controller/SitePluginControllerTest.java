package com.fairylandfuture.gateway.interfaces.rest.controller;

import com.fairylandfuture.gateway.application.contract.command.PluginCommand;
import com.fairylandfuture.gateway.application.contract.result.plugin.EffectivePluginResult;
import com.fairylandfuture.gateway.application.contract.result.plugin.EffectivePluginsResult;
import com.fairylandfuture.gateway.application.contract.result.plugin.PluginConfigResult;
import com.fairylandfuture.gateway.application.contract.result.plugin.PluginPreviewResult;
import com.fairylandfuture.gateway.application.contract.shared.PluginLocation;
import com.fairylandfuture.gateway.common.enums.ChangeImpact;
import com.fairylandfuture.gateway.common.enums.PluginMode;
import com.fairylandfuture.gateway.common.enums.PluginScope;
import com.fairylandfuture.gateway.common.enums.PluginSource;
import com.fairylandfuture.gateway.common.enums.RateLimitBy;
import com.fairylandfuture.gateway.common.enums.SiteRuleType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpMethod;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class SitePluginControllerTest extends ControllerTest {

    private static final String SITE = "/api/v1/sites/1/plugins";
    private static final String RULE = "/api/v1/sites/1/rules/2/plugins";

    /**
     * 站点层的路径没有 ruleId。
     */
    private static PluginLocation location(Long ruleId) {
        return ruleId == null ? PluginLocation.site(1) : PluginLocation.rule(1, ruleId);
    }

    private static PluginConfigResult config(Long ruleId) {
        return new PluginConfigResult("rate-limiting", ruleId == null ? PluginScope.SITE : PluginScope.RULE, 1L,
                ruleId, PluginMode.OVERRIDE, false, Map.of("second", 50), true, null, CREATED);
    }

    private static String configJson(Long ruleId) {
        return "{\"name\":\"rate-limiting\",\"scope\":\"" + (ruleId == null ? "SITE" : "RULE") + "\",\"siteId\":1,"
                + (ruleId == null ? "" : "\"ruleId\":" + ruleId + ",")
                + "\"mode\":\"OVERRIDE\",\"enforced\":false,\"config\":{\"second\":50},\"overriddenByEnforced\":true,"
                + "\"updatedAt\":\"2026-01-02T03:04:05Z\"}";
    }

    @ParameterizedTest
    @CsvSource({SITE + ",", RULE + ",2"})
    void listsTheSettingsOfOneLevel(String uri, Long ruleId) {
        given(plugins.list(same(ADMIN), any())).willReturn(List.of(config(ruleId)));

        assertData(call(HttpMethod.GET, uri, null), 200, "[" + configJson(ruleId) + "]");

        ArgumentCaptor<PluginLocation> location = ArgumentCaptor.forClass(PluginLocation.class);
        verify(plugins).list(same(ADMIN), location.capture());
        assertThat(location.getValue()).usingRecursiveComparison().isEqualTo(location(ruleId));
    }

    @ParameterizedTest
    @CsvSource({SITE + ",", RULE + ",2"})
    void putsTheSetting(String uri, Long ruleId) {
        given(plugins.put(same(ADMIN), any(), eq("rate-limiting"), any())).willReturn(config(ruleId));

        assertData(call(HttpMethod.PUT, uri + "/rate-limiting",
                "{\"mode\":\"OVERRIDE\",\"config\":{\"second\":50},\"enforced\":true}"), 200, configJson(ruleId));

        ArgumentCaptor<PluginLocation> location = ArgumentCaptor.forClass(PluginLocation.class);
        ArgumentCaptor<PluginCommand> command = ArgumentCaptor.forClass(PluginCommand.class);
        verify(plugins).put(same(ADMIN), location.capture(), eq("rate-limiting"), command.capture());
        assertThat(location.getValue()).usingRecursiveComparison().isEqualTo(location(ruleId));
        assertThat(command.getValue()).usingRecursiveComparison()
                .isEqualTo(new PluginCommand(PluginMode.OVERRIDE, Map.of("second", 50), true));
    }

    /**
     * 配置里显式的 null 和没有填写含义不同:应用层要看到它才能拒绝。
     */
    @Test
    void keepsExplicitNullsInTheConfig() {
        given(plugins.put(same(ADMIN), any(), eq("ip-restriction"), any())).willReturn(config(null));

        assertThat(call(HttpMethod.PUT, SITE + "/ip-restriction",
                "{\"mode\":\"OVERRIDE\",\"config\":{\"allow\":null,\"deny\":[]}}")).hasStatusOk();

        ArgumentCaptor<PluginCommand> command = ArgumentCaptor.forClass(PluginCommand.class);
        verify(plugins).put(same(ADMIN), any(), eq("ip-restriction"), command.capture());
        Map<String, Object> expected = new LinkedHashMap<>();
        expected.put("allow", null);
        expected.put("deny", List.of());
        assertThat(command.getValue().getConfig()).containsExactlyEntriesOf(expected);
        assertThat(command.getValue().getEnforced()).isNull();
    }

    @ParameterizedTest
    @CsvSource({SITE + ",", RULE + ",2"})
    void removesTheSettingOfOneLevel(String uri, Long ruleId) {
        assertNoContent(call(HttpMethod.DELETE, uri + "/cors", null));

        ArgumentCaptor<PluginLocation> location = ArgumentCaptor.forClass(PluginLocation.class);
        verify(plugins).delete(same(ADMIN), location.capture(), eq("cors"));
        assertThat(location.getValue()).usingRecursiveComparison().isEqualTo(location(ruleId));
    }

    /**
     * 前后的生效结果里不适用的字段不返回,变化本身的 null 字段照常返回。
     */
    @ParameterizedTest
    @CsvSource({SITE + ",", RULE + ",2"})
    void previewsAChange(String uri, Long ruleId) {
        EffectivePluginResult before = new EffectivePluginResult("key-auth", PluginMode.INHERIT, true,
                PluginSource.SITE, false, Map.of(), null, null, null, null);
        EffectivePluginResult after = new EffectivePluginResult("key-auth", PluginMode.INHERIT, false,
                PluginSource.NONE, false, null, null, null, null, null);
        given(plugins.preview(same(ADMIN), any(), eq("key-auth"), any())).willReturn(new PluginPreviewResult(
                1, 2, 3, 4, true, List.of(new PluginPreviewResult.RuleChange(1, "订单", 2, "/api/", true, false,
                List.of(new PluginPreviewResult.PluginChange("key-auth", ChangeImpact.RELAXED, before, after)),
                RateLimitBy.KEY, null, 426, null))));

        assertData(call(HttpMethod.POST, uri + "/key-auth/preview", "{\"mode\":\"INHERIT\"}"), 200, """
                {"affectedSiteCount":1,"affectedRuleCount":2,"relaxedRuleCount":3,"reviewRuleCount":4,"truncated":true,
                "changes":[{"siteId":1,"siteName":"订单","ruleId":2,"path":"/api/","relaxed":true,"review":false,
                "plugins":[{"name":"key-auth","impact":"RELAXED",
                "before":{"name":"key-auth","mode":"INHERIT","enabled":true,"source":"SITE","enforced":false,
                "config":{}},
                "after":{"name":"key-auth","mode":"INHERIT","enabled":false,"source":"NONE","enforced":false}}],
                "rateLimitByBefore":"KEY","rateLimitByAfter":null,
                "httpRedirectStatusBefore":426,"httpRedirectStatusAfter":null}]}""");

        ArgumentCaptor<PluginLocation> location = ArgumentCaptor.forClass(PluginLocation.class);
        ArgumentCaptor<PluginCommand> command = ArgumentCaptor.forClass(PluginCommand.class);
        verify(plugins).preview(same(ADMIN), location.capture(), eq("key-auth"), command.capture());
        assertThat(location.getValue()).usingRecursiveComparison().isEqualTo(location(ruleId));
        assertThat(command.getValue()).usingRecursiveComparison()
                .isEqualTo(new PluginCommand(PluginMode.INHERIT, null, null));
    }

    @Test
    void showsWhatARuleEndsUpWith() {
        Map<String, Object> ip = new LinkedHashMap<>();
        ip.put("allow", List.of());
        ip.put("deny", List.of("192.0.2.1"));
        given(plugins.effective(same(ADMIN), eq(1L), eq(2L))).willReturn(new EffectivePluginsResult(
                1, 2, "/api/", SiteRuleType.PROXY, List.of(
                new EffectivePluginResult("ip-restriction", PluginMode.DISABLED, true, null, null, ip,
                        PluginSource.NONE, List.of(PluginSource.GLOBAL, PluginSource.RULE), List.of("deny"), 3),
                new EffectivePluginResult("rate-limiting", PluginMode.INHERIT, true, PluginSource.GLOBAL, true,
                        Map.of("second", 100), null, null, null, null)),
                RateLimitBy.IP, null));

        assertData(call(HttpMethod.GET, RULE + "/effective", null), 200, """
                {"siteId":1,"ruleId":2,"path":"/api/","type":"PROXY","plugins":[
                {"name":"ip-restriction","mode":"DISABLED","enabled":true,
                "config":{"allow":[],"deny":["192.0.2.1"]},"sources":{"allow":"NONE","deny":["GLOBAL","RULE"]},
                "enforcedFields":["deny"],"globalDenyCount":3},
                {"name":"rate-limiting","mode":"INHERIT","enabled":true,"source":"GLOBAL","enforced":true,
                "config":{"second":100}}],
                "rateLimitBy":"IP","httpRedirectStatus":null}""");
    }

    @Test
    void rejectsInvalidRequests() {
        for (String uri : List.of(SITE + "/cors", RULE + "/cors")) {
            assertInvalid(HttpMethod.PUT, uri, "{\"config\":{}}", "mode");
            assertInvalid(HttpMethod.POST, uri + "/preview", "{}", "mode");
            assertBadRequest(HttpMethod.PUT, uri, "{\"mode\":\"ON\"}");
            assertBadRequest(HttpMethod.PUT, uri, "{\"mode\":\"OVERRIDE\",\"enabled\":true}");
            assertBadRequest(HttpMethod.PUT, uri, "{\"mode\":\"OVERRIDE\",\"config\":[]}");
        }
        assertBadRequest(HttpMethod.GET, "/api/v1/sites/1/rules/abc/plugins", null);
        verifyNoInteractions(plugins);
    }
}
