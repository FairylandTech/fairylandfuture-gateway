package com.fairylandfuture.gateway.interfaces.web.openapi;

import com.fairylandfuture.gateway.application.contract.command.SiteCommand;
import com.fairylandfuture.gateway.application.contract.command.SiteCommand.RuleCommand;
import com.fairylandfuture.gateway.application.contract.result.site.SiteResult;
import com.fairylandfuture.gateway.common.enums.PluginMode;
import com.fairylandfuture.gateway.common.enums.SiteRuleType;
import com.fairylandfuture.gateway.interfaces.WebLayerTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpMethod;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;

/**
 * 新增接口或字段时没有写说明,这里会失败。
 */
class OpenApiTest extends WebLayerTest {

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    RequestMappingHandlerMapping mappings;

    private JsonNode api;
    private final Map<String, JsonNode> operations = new TreeMap<>();

    @BeforeEach
    void readDocument() {
        api = new JsonMapper().readTree(mvc.get().uri("/ui/api-docs").exchange().getResponse().getContentAsByteArray());
        api.get("paths").properties().forEach(path -> path.getValue().properties().forEach(operation ->
                operations.put(operation.getKey().toUpperCase(Locale.ROOT) + " " + path.getKey(),
                        operation.getValue())));
    }

    @Test
    void containsEveryApiEndpoint() {
        var expected = new TreeSet<String>();
        mappings.getHandlerMethods().keySet().forEach(info -> info.getPatternValues().stream()
                .filter(pattern -> pattern.startsWith("/api/"))
                .forEach(pattern -> info.getMethodsCondition().getMethods()
                        .forEach(method -> expected.add(method + " " + pattern))));
        assertThat(expected).as("控制器没有被扫描到时,两边都是空的").isNotEmpty();
        assertThat(operations.keySet()).containsExactlyElementsOf(expected);
    }

    @Test
    void everythingIsDescribed() {
        assertThat(operations).allSatisfy((name, operation) -> {
            assertThat(operation.path("summary").asString("")).isNotBlank();
            assertThat(operation.path("tags")).hasSize(1);
        });
        assertThat(api.get("tags")).allSatisfy(tag -> assertThat(tag.path("description").asString("")).isNotBlank());
        api.at("/components/schemas").properties().forEach(schema ->
                assertThat(schema.getValue().path("properties").properties()).allSatisfy(property ->
                        assertThat(property.getValue().path("description").asString(""))
                                .as(schema.getKey() + "." + property.getKey()).isNotBlank()));
    }

    @Test
    void marksAdminOnlyOperations() {
        assertThat(operations.get("POST /api/v1/upstreams").get("description").asString()).contains("需要管理员权限");
        for (String open : List.of("GET /api/v1/upstreams", "POST /api/v1/sites", "POST /api/v1/sites/{siteId}/keys",
                "GET /api/v1/overview", "GET /api/v1/certificates", "GET /api/v1/search")) {
            assertThat(operations.get(open).path("description").asString("")).as(open).doesNotContain("需要管理员权限");
        }
    }

    @Test
    void requiresKeyAndUsesRelativeAddress() {
        assertThat(api.at("/security/0/API Key").isArray()).isTrue();
        assertThat(api.at("/components/securitySchemes/API Key/scheme").asString()).isEqualTo("bearer");
        assertThat(api.at("/servers/0/url").asString()).isEqualTo("/");
    }

    /**
     * 照着示例提交,接口层不会拒绝,内容原样交给应用层。
     * 示例里的域名、后端和插件配置能不能通过业务校验,要有应用层才知道,由 gateway-bootstrap 的 OpenApiTest 验证。
     */
    @Test
    void siteExampleIsAccepted() {
        String example = api.at("/components/schemas/SiteRequest/example").toString();
        given(sites.create(any(), any())).willReturn(new SiteResult(1, "订单接口", "admin", List.of("api.example.com"),
                true, List.of(), List.of(), List.of(), null, null, Instant.EPOCH, Instant.EPOCH));

        assertThat(call(HttpMethod.POST, "/api/v1/sites", example)).hasStatus(201);

        ArgumentCaptor<SiteCommand> command = ArgumentCaptor.forClass(SiteCommand.class);
        verify(sites).create(same(ADMIN), command.capture());
        assertThat(command.getValue().getName()).isEqualTo("订单接口");
        assertThat(command.getValue().getDomains()).containsExactly("api.example.com");
        assertThat(command.getValue().isForceHttps()).isTrue();
        assertThat(command.getValue().getInitialPlugins()).containsOnlyKeys("ip-restriction");
        assertThat(command.getValue().getInitialPlugins().get("ip-restriction")).satisfies(plugin -> {
            assertThat(plugin.getMode()).isEqualTo(PluginMode.OVERRIDE);
            assertThat(plugin.getConfig()).isEqualTo(Map.of("deny", List.of("203.0.113.9")));
        });
        assertThat(command.getValue().getRules()).singleElement().satisfies(rule -> {
            assertThat(rule.getPath()).isEqualTo("/");
            assertThat(rule.getType()).isEqualTo(SiteRuleType.PROXY);
            assertThat(rule.getUpstream()).isEqualTo("order-api");
            assertThat(rule.getWebsocket()).isFalse();
            assertThat(rule.getInitialPlugins()).extractingByKey("rate-limiting").satisfies(plugin ->
                    assertThat(plugin.getConfig()).isEqualTo(Map.of("second", 10, "minute", 300)));
        });
    }
}
