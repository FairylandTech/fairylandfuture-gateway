package com.fairylandfuture.gateway;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * API 文档里的示例要能通过全部校验。示例写在接口层,业务校验在应用层和领域层,只有装配好的应用能一起验证。
 * 示例能被解析成请求,由 gateway-interfaces 的 OpenApiTest 验证。
 */
class OpenApiExampleTest extends IntegrationTest {

    /**
     * 照着示例提交就能成功。
     */
    @Test
    void siteExampleIsAccepted() {
        JsonNode api = new JsonMapper().readTree(
                mvc.get().uri("/ui/api-docs").exchange().getResponse().getContentAsByteArray());
        createUpstream("order-api", "backend:8080");
        String example = api.at("/components/schemas/SiteRequest/example").toString();
        assertThat(call(HttpMethod.POST, "/api/v1/sites", example)).hasStatus(201);
    }
}
