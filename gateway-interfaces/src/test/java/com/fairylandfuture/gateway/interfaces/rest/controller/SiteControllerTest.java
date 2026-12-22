package com.fairylandfuture.gateway.interfaces.rest.controller;

import com.fairylandfuture.gateway.application.contract.command.PluginCommand;
import com.fairylandfuture.gateway.application.contract.command.SiteCommand;
import com.fairylandfuture.gateway.application.contract.result.site.SiteResult;
import com.fairylandfuture.gateway.application.contract.shared.RateLimitSetting;
import com.fairylandfuture.gateway.common.enums.PluginMode;
import com.fairylandfuture.gateway.common.enums.SiteRuleType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpMethod;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class SiteControllerTest extends ControllerTest {

    private static final String MINIMAL = """
            {"name":"站点","domains":["a.example.com"],"rules":[{"path":"/","type":"STATIC"}]}""";

    private static final SiteResult SITE = new SiteResult(3, "接口", "alice",
            List.of("b.example.com", "a.example.com"), true, List.of("203.0.113.0/24"), List.of(),
            List.of(new SiteResult.RuleResult(8, "/api/", SiteRuleType.PROXY, "web", false, null, true,
                            new RateLimitSetting(5, null, 100), 360, null),
                    new SiteResult.RuleResult(9, "/", SiteRuleType.STATIC, null, null, true, null, null, null, false)),
            null, null, CREATED, UPDATED);

    /**
     * 不适用于规则类型的字段不返回,站点的 null 字段照常返回。
     */
    private static final String SITE_JSON = """
            {"id":3,"name":"接口","owner":"alice","domains":["b.example.com","a.example.com"],"forceHttps":true,
            "ipAllow":["203.0.113.0/24"],"ipDeny":[],"rules":[
            {"ruleId":8,"path":"/api/","type":"PROXY","upstream":"web","websocket":false,"requireKey":true,
            "rateLimit":{"second":5,"hour":100},"readTimeout":360},
            {"ruleId":9,"path":"/","type":"STATIC","spaFallback":true,"stripPrefix":false}],
            "currentRelease":null,"externalRef":null,
            "createdAt":"2026-01-02T03:04:05Z","updatedAt":"2026-02-03T04:05:06Z"}""";

    private SiteCommand created(String body) {
        given(sites.create(same(ADMIN), any())).willReturn(SITE);
        assertThat(call(HttpMethod.POST, "/api/v1/sites", body)).hasStatus(201);
        ArgumentCaptor<SiteCommand> command = ArgumentCaptor.forClass(SiteCommand.class);
        verify(sites).create(same(ADMIN), command.capture());
        return command.getValue();
    }

    @Test
    void omittedFieldsGetTheirDefaults() {
        assertThat(created(MINIMAL)).usingRecursiveComparison().isEqualTo(SiteCommand.builder()
                .name("站点").domains(List.of("a.example.com")).forceHttps(true).preservePlugins(false)
                .rules(List.of(SiteCommand.RuleCommand.builder().path("/").type(SiteRuleType.STATIC).build()))
                .build());
    }

    @Test
    void passesEveryFieldOfTheSiteAndItsRules() {
        SiteCommand command = created("""
                {"name":"接口","domains":["B.example.com","a.example.com"],"forceHttps":false,
                 "ipAllow":["10.0.0.0/8"],"ipDeny":["10.0.0.9"],"owner":"bob","externalRef":"order-1",
                 "rules":[{"ruleId":8,"path":"/api/","type":"PROXY","upstream":"web","websocket":true,
                           "requireKey":true,"rateLimit":{"second":5,"minute":60,"hour":600},"readTimeout":360},
                          {"path":"/docs/","type":"STATIC","spaFallback":true,"stripPrefix":false}]}""");

        assertThat(command).usingRecursiveComparison().isEqualTo(SiteCommand.builder()
                .name("接口").domains(List.of("B.example.com", "a.example.com")).forceHttps(false)
                .ipAllow(List.of("10.0.0.0/8")).ipDeny(List.of("10.0.0.9")).owner("bob").externalRef("order-1")
                .rules(List.of(
                        SiteCommand.RuleCommand.builder().ruleId(8L).path("/api/").type(SiteRuleType.PROXY)
                                .upstream("web").websocket(true).requireKey(true)
                                .rateLimit(new RateLimitSetting(5, 60, 600)).readTimeout(360).build(),
                        SiteCommand.RuleCommand.builder().path("/docs/").type(SiteRuleType.STATIC).spaFallback(true)
                                .stripPrefix(false).build()))
                .build());
    }

    @Test
    void passesInitialPluginsOfTheSiteAndTheRules() {
        SiteCommand command = created("""
                {"name":"订单","domains":["a.example.com"],"preservePlugins":true,
                 "initialPlugins":{"rate-limiting":{"mode":"OVERRIDE","config":{"second":10},"enforced":false},
                                   "cors":{"mode":"DISABLED"}},
                 "rules":[{"path":"/","type":"PROXY","upstream":"web",
                           "initialPlugins":{"key-auth":{"mode":"OVERRIDE","config":{}}}},
                          {"path":"/b","type":"PROXY","upstream":"web","initialPlugins":{}}]}""");

        assertThat(command.isPreservePlugins()).isTrue();
        // 插件保持填写的顺序
        assertThat(command.getInitialPlugins().keySet()).containsExactly("rate-limiting", "cors");
        assertThat(command.getInitialPlugins()).usingRecursiveComparison().isEqualTo(Map.of(
                "rate-limiting", new PluginCommand(PluginMode.OVERRIDE, Map.of("second", 10), false),
                "cors", new PluginCommand(PluginMode.DISABLED, null, null)));
        assertThat(command.getRules().get(0).getInitialPlugins()).usingRecursiveComparison().isEqualTo(Map.of(
                "key-auth", new PluginCommand(PluginMode.OVERRIDE, Map.of(), null)));
        // 空对象表示“没有插件”,与没有传不同
        assertThat(command.getRules().get(1).getInitialPlugins()).isNotNull().isEmpty();
    }

    /**
     * 旧字段的空列表、空字符串的 externalRef 和没有传含义不同,不能变成 null。
     */
    @Test
    void keepsEmptyValuesApartFromOmittedOnes() {
        SiteCommand command = created("""
                {"name":"站点","domains":["a.example.com"],"ipAllow":[],"ipDeny":[],"externalRef":"",
                 "rules":[{"path":"/","type":"PROXY","upstream":"web","requireKey":false,"rateLimit":{}}]}""");

        assertThat(command.getIpAllow()).isNotNull().isEmpty();
        assertThat(command.getIpDeny()).isNotNull().isEmpty();
        assertThat(command.getExternalRef()).isEmpty();
        assertThat(command.getRules().getFirst().getRequireKey()).isFalse();
        // 一个限额都没有时由应用层拒绝
        assertThat(command.getRules().getFirst().getRateLimit()).usingRecursiveComparison()
                .isEqualTo(new RateLimitSetting(null, null, null));
    }

    @Test
    void createReturnsTheSite() {
        given(sites.create(same(ADMIN), any())).willReturn(SITE);

        assertData(call(HttpMethod.POST, "/api/v1/sites", MINIMAL), 201, SITE_JSON);
    }

    @Test
    void updatePassesTheIdAndReturnsTheSite() {
        given(sites.update(same(ADMIN), eq(3L), any())).willReturn(SITE);

        assertData(call(HttpMethod.PUT, "/api/v1/sites/3", MINIMAL), 200, SITE_JSON);

        ArgumentCaptor<SiteCommand> command = ArgumentCaptor.forClass(SiteCommand.class);
        verify(sites).update(same(ADMIN), eq(3L), command.capture());
        assertThat(command.getValue().getName()).isEqualTo("站点");
        assertThat(command.getValue().getOwner()).isNull();
        assertThat(command.getValue().getExternalRef()).isNull();
    }

    @Test
    void getsAndListsSites() {
        given(sites.get(3)).willReturn(SITE);
        given(sites.list(same(ADMIN), eq("order 1"))).willReturn(List.of(SITE));

        assertData(call(HttpMethod.GET, "/api/v1/sites/3", null), 200, SITE_JSON);
        assertData(call(HttpMethod.GET, "/api/v1/sites?externalRef=order 1", null), 200, "[" + SITE_JSON + "]");
        assertData(call(HttpMethod.GET, "/api/v1/sites", null), 200, "[]");
    }

    @Test
    void deletesTheSite() {
        assertNoContent(call(HttpMethod.DELETE, "/api/v1/sites/3", null));

        verify(sites).delete(3);
    }

    @Test
    void rejectsMissingAndOversizedFields() {
        String uri = "/api/v1/sites";
        assertInvalid(HttpMethod.POST, uri, MINIMAL.replace("\"name\":\"站点\",", ""), "name");
        assertInvalid(HttpMethod.POST, uri, MINIMAL.replace("站点", "  "), "name");
        assertInvalid(HttpMethod.POST, uri, MINIMAL.replace("站点", "a".repeat(101)), "name");
        assertInvalid(HttpMethod.POST, uri, MINIMAL.replace("[\"a.example.com\"]", "[]"), "domains");
        assertInvalid(HttpMethod.POST, uri, "{\"name\":\"a\",\"domains\":[\"a.example.com\"]}", "rules");
        assertInvalid(HttpMethod.POST, uri, "{\"name\":\"a\",\"domains\":[\"a.example.com\"],\"rules\":[]}", "rules");
        assertInvalid(HttpMethod.POST, uri,
                "{\"name\":\"a\",\"domains\":[\"a.example.com\"],\"rules\":[null]}", "rules[0]");
        String tooManyRules = IntStream.range(0, 51).mapToObj(i -> "{\"path\":\"/p" + i + "\",\"type\":\"STATIC\"}")
                .collect(Collectors.joining(",", "{\"name\":\"a\",\"domains\":[\"a\"],\"rules\":[", "]}"));
        assertInvalid(HttpMethod.POST, uri, tooManyRules, "rules");
        String tooManyAddresses = "[" + String.join(",", Collections.nCopies(201, "\"10.0.0.1\"")) + "]";
        for (String field : List.of("ipAllow", "ipDeny")) {
            assertInvalid(HttpMethod.POST, uri,
                    MINIMAL.replaceFirst("\\{", "{\"" + field + "\":" + tooManyAddresses + ","), field);
        }
        assertInvalid(HttpMethod.POST, uri,
                MINIMAL.replaceFirst("\\{", "{\"externalRef\":\"" + "a".repeat(101) + "\","), "externalRef");
        // 修改用同样的校验
        assertInvalid(HttpMethod.PUT, "/api/v1/sites/1", MINIMAL.replace("站点", ""), "name");
        verifyNoInteractions(sites);
    }

    @Test
    void rejectsInvalidRules() {
        String uri = "/api/v1/sites";
        assertInvalid(HttpMethod.POST, uri, MINIMAL.replace("\"path\":\"/\",", ""), "rules[0].path");
        assertInvalid(HttpMethod.POST, uri, MINIMAL.replace(",\"type\":\"STATIC\"", ""), "rules[0].type");
        for (String limit : List.of("{\"second\":0}", "{\"minute\":-1}", "{\"hour\":0}")) {
            assertInvalid(HttpMethod.POST, uri, MINIMAL.replace("\"path\"", "\"rateLimit\":" + limit + ",\"path\""),
                    "rules[0].rateLimit." + limit.split("\"")[1]);
        }
        assertInvalid(HttpMethod.POST, uri,
                MINIMAL.replace("\"path\"", "\"initialPlugins\":{\"cors\":{}},\"path\""),
                "rules[0].initialPlugins[cors].mode");
        assertInvalid(HttpMethod.POST, uri,
                MINIMAL.replaceFirst("\\{", "{\"initialPlugins\":{\"cors\":{}},"), "initialPlugins[cors].mode");
        verifyNoInteractions(sites);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"name\":\"a\",\"nmae\":1}",
            "{\"rules\":[{\"path\":\"/\",\"type\":\"STATIC\",\"spa\":true}]}",
            "{\"rules\":[{\"path\":\"/\",\"type\":\"REDIRECT\"}]}",
            "{\"rules\":[{\"rateLimit\":{\"day\":1}}]}",
            "{\"rules\":[{\"ruleId\":\"x\"}]}",
            "{\"initialPlugins\":{\"cors\":{\"mode\":\"OVERRIDE\",\"conf\":{}}}}",
            "{\"domains\":\"a.example.com\"}",
            "{"})
    void rejectsBodiesItCannotRead(String body) {
        assertBadRequest(HttpMethod.POST, "/api/v1/sites", body);
        verifyNoInteractions(sites);
    }

    @Test
    void siteIdMustBeANumber() {
        Arrays.stream(new HttpMethod[]{HttpMethod.GET, HttpMethod.DELETE})
                .forEach(method -> assertBadRequest(method, "/api/v1/sites/abc", null));
        verifyNoInteractions(sites);
    }
}
