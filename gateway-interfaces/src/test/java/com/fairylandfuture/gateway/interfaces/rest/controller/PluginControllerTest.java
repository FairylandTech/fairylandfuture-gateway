package com.fairylandfuture.gateway.interfaces.rest.controller;

import com.fairylandfuture.gateway.application.contract.command.PluginCommand;
import com.fairylandfuture.gateway.application.contract.result.plugin.PluginConfigResult;
import com.fairylandfuture.gateway.application.contract.result.plugin.PluginDefinitionResult;
import com.fairylandfuture.gateway.application.contract.result.plugin.PluginPreviewResult;
import com.fairylandfuture.gateway.application.contract.shared.PluginLocation;
import com.fairylandfuture.gateway.common.enums.PluginFieldType;
import com.fairylandfuture.gateway.common.enums.PluginMode;
import com.fairylandfuture.gateway.common.enums.PluginScope;
import com.fairylandfuture.gateway.common.enums.SiteRuleType;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpMethod;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class PluginControllerTest extends ControllerTest {

    private static final String GLOBAL = "/api/v1/global/plugins";

    private static final PluginDefinitionResult DEFINITION = new PluginDefinitionResult("request-size-limiting",
            "请求大小", "限制请求体", List.of(PluginScope.SITE, PluginScope.RULE), List.of(SiteRuleType.PROXY), List.of(
            new PluginDefinitionResult.FieldResult("allowedPayloadSize", PluginFieldType.INTEGER, "大小", true, 128,
                    1L, 4096L, null, List.of()),
            new PluginDefinitionResult.FieldResult("sizeUnit", PluginFieldType.ENUM, "单位", false, "megabytes",
                    null, null, null, List.of("bytes", "megabytes")),
            new PluginDefinitionResult.FieldResult("names", PluginFieldType.STRING_LIST, "名称", false, null,
                    null, null, 20, List.of())));

    /**
     * 不适用于字段类型的项和空的 options 不返回。
     */
    private static final String DEFINITION_JSON = """
            {"name":"request-size-limiting","title":"请求大小","description":"限制请求体","scopes":["SITE","RULE"],
            "ruleTypes":["PROXY"],"fields":[
            {"name":"allowedPayloadSize","type":"INTEGER","description":"大小","required":true,"defaultValue":128,
            "minimum":1,"maximum":4096},
            {"name":"sizeUnit","type":"ENUM","description":"单位","required":false,"defaultValue":"megabytes",
            "options":["bytes","megabytes"]},
            {"name":"names","type":"STRING_LIST","description":"名称","required":false,"maxItems":20}]}""";

    private static final PluginConfigResult CONFIG = new PluginConfigResult("ip-restriction", PluginScope.GLOBAL, null,
            null, PluginMode.OVERRIDE, true, Map.of("deny", List.of("192.0.2.1")), false, true, CREATED);

    private static final String CONFIG_JSON = """
            {"name":"ip-restriction","scope":"GLOBAL","mode":"OVERRIDE","enforced":true,
            "config":{"deny":["192.0.2.1"]},"overriddenByEnforced":false,"globalDenyEnforced":true,
            "updatedAt":"2026-01-02T03:04:05Z"}""";

    @Test
    void listsTheCatalogForTheCaller() {
        given(plugins.catalog(same(USER))).willReturn(List.of(DEFINITION));

        assertData(callAs(USER, HttpMethod.GET, "/api/v1/plugins", null), 200, "[" + DEFINITION_JSON + "]");
    }

    @Test
    void returnsTheFormOfAPlugin() {
        given(plugins.schema(same(USER), eq("request-size-limiting"))).willReturn(DEFINITION);

        assertData(callAs(USER, HttpMethod.GET, "/api/v1/plugins/request-size-limiting/schema", null), 200,
                DEFINITION_JSON);
    }

    @Test
    void listsGlobalSettings() {
        given(plugins.list(same(ADMIN), any())).willReturn(List.of(CONFIG));

        assertData(call(HttpMethod.GET, GLOBAL, null), 200, "[" + CONFIG_JSON + "]");

        ArgumentCaptor<PluginLocation> location = ArgumentCaptor.forClass(PluginLocation.class);
        verify(plugins).list(same(ADMIN), location.capture());
        assertThat(location.getValue()).usingRecursiveComparison().isEqualTo(PluginLocation.global());
    }

    @Test
    void putsAGlobalSetting() {
        given(plugins.put(same(ADMIN), any(), eq("ip-restriction"), any())).willReturn(CONFIG);

        assertData(call(HttpMethod.PUT, GLOBAL + "/ip-restriction",
                "{\"mode\":\"OVERRIDE\",\"config\":{\"deny\":[\"192.0.2.1\"]},\"enforced\":true}"), 200, CONFIG_JSON);

        ArgumentCaptor<PluginLocation> location = ArgumentCaptor.forClass(PluginLocation.class);
        ArgumentCaptor<PluginCommand> command = ArgumentCaptor.forClass(PluginCommand.class);
        verify(plugins).put(same(ADMIN), location.capture(), eq("ip-restriction"), command.capture());
        assertThat(location.getValue()).usingRecursiveComparison().isEqualTo(PluginLocation.global());
        assertThat(command.getValue()).usingRecursiveComparison().isEqualTo(
                new PluginCommand(PluginMode.OVERRIDE, Map.of("deny", List.of("192.0.2.1")), true));
    }

    @Test
    void removesAGlobalSetting() {
        assertNoContent(call(HttpMethod.DELETE, GLOBAL + "/cors", null));

        ArgumentCaptor<PluginLocation> location = ArgumentCaptor.forClass(PluginLocation.class);
        verify(plugins).delete(same(ADMIN), location.capture(), eq("cors"));
        assertThat(location.getValue()).usingRecursiveComparison().isEqualTo(PluginLocation.global());
    }

    @Test
    void previewsAGlobalChange() {
        given(plugins.preview(same(ADMIN), any(), eq("cors"), any()))
                .willReturn(new PluginPreviewResult(0, 0, 0, 0, false, List.of()));

        assertData(call(HttpMethod.POST, GLOBAL + "/cors/preview", "{\"mode\":\"INHERIT\"}"), 200, """
                {"affectedSiteCount":0,"affectedRuleCount":0,"relaxedRuleCount":0,"reviewRuleCount":0,
                "truncated":false,"changes":[]}""");

        ArgumentCaptor<PluginLocation> location = ArgumentCaptor.forClass(PluginLocation.class);
        ArgumentCaptor<PluginCommand> command = ArgumentCaptor.forClass(PluginCommand.class);
        verify(plugins).preview(same(ADMIN), location.capture(), eq("cors"), command.capture());
        assertThat(location.getValue()).usingRecursiveComparison().isEqualTo(PluginLocation.global());
        assertThat(command.getValue().getMode()).isEqualTo(PluginMode.INHERIT);
    }

    @Test
    void rejectsInvalidRequests() {
        assertInvalid(HttpMethod.PUT, GLOBAL + "/cors", "{}", "mode");
        assertInvalid(HttpMethod.POST, GLOBAL + "/cors/preview", "{\"config\":{}}", "mode");
        assertBadRequest(HttpMethod.PUT, GLOBAL + "/cors", "{\"mode\":\"OVERRIDE\",\"scope\":\"SITE\"}");
        verifyNoInteractions(plugins);
    }
}
