package com.fairylandfuture.gateway.interfaces.web.security;

import com.fairylandfuture.gateway.interfaces.WebLayerTest;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * manager 只提供 API 文档的页面,管理页面由单独部署的前端提供。
 * 文档的地址由 application.yml 里的 springdoc 设置决定,WebLayerTest 里重复了一份。
 */
class ApiDocsPageTest extends WebLayerTest {

    @ParameterizedTest
    @ValueSource(strings = {"/ui/swagger-ui/index.html", "/ui/swagger-ui/swagger-initializer.js", "/ui/api-docs",
            "/ui/api-docs/swagger-config"})
    void servesApiDocsWithoutKey(String path) {
        MvcTestResult result = mvc.get().uri(path).exchange();
        assertThat(result).hasStatusOk().headers().hasValue("X-Content-Type-Options", "nosniff");
        assertThat(result.getResponse().getHeader("Content-Security-Policy"))
                .contains("script-src 'self'", "frame-ancestors 'none'");
    }

    @ParameterizedTest
    @ValueSource(strings = {"/", "/index.html", "/ui/app.js", "/ui/app.css", "/ui/", "/ui/other.js",
            "/ui/../api/v1/sites", "/application.yml", "/v3/api-docs", "/swagger-ui/index.html",
            "/ui/swagger-ui/../../api/v1/sites", "/ui/swagger-ui/a/b", "/ui/api-docs/x"})
    void everythingElseNeedsKey(String path) {
        assertThat(mvc.get().uri(path)).hasStatus(401);
    }
}
