package com.fairylandfuture.gateway.interfaces.web.openapi;

import com.fairylandfuture.gateway.IntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpMethod;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 新增接口或字段时没有写说明,这里会失败。
 */
class OpenApiTest extends IntegrationTest {

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    RequestMappingHandlerMapping mappings;

    private JsonNode api;
    private final Map<String, JsonNode> operations = new TreeMap<>();

    @BeforeEach
    void readDocument() {
        api = new JsonMapper().readTree(mvc.get().uri("/ui/api-docs").exchange().getResponse().getContentAsByteArray());
        api.get("paths").properties().forEach(path -> path.getValue().properties().forEach(operation ->
                operations.put(operation.getKey().toUpperCase(Locale.ROOT) + " " + path.getKey(), operation.getValue())));
    }

    @Test
    void containsEveryApiEndpoint() {
        var expected = new TreeSet<String>();
        mappings.getHandlerMethods().keySet().forEach(info -> info.getPatternValues().stream()
                .filter(pattern -> pattern.startsWith("/api/"))
                .forEach(pattern -> info.getMethodsCondition().getMethods()
                        .forEach(method -> expected.add(method + " " + pattern))));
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
     * 照着示例提交就能成功。
     */
    @Test
    void siteExampleIsAccepted() {
        createUpstream("order-api", "backend:8080");
        String example = api.at("/components/schemas/SiteRequest/example").toString();
        assertThat(call(HttpMethod.POST, "/api/v1/sites", example)).hasStatus(201);
    }
}
