package com.fairylandfuture.gateway.application.service;

import com.fairylandfuture.gateway.IntegrationTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpMethod;
import org.springframework.test.context.TestPropertySource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 管理域名的页面由单独部署的前端提供。
 */
@ExtendWith(OutputCaptureExtension.class)
@TestPropertySource(properties = {
        "gateway.admin-domain=admin.example.com", "gateway.admin-allow=203.0.113.0/24",
        "gateway.web-url=http://admin-web:8080/"})
class AdminWebTest extends IntegrationTest {

    @Autowired
    CertificateIssuer worker;
    @Autowired
    AdminHostInitializer adminDomain;

    @AfterEach
    void cleanUp() { // 其他测试类没有设置管理域名
        jdbc.sql("delete from certificates").update();
    }

    @Test
    void isInSyncAfterLoadingOnce() {
        reconcile();
        assertThat(kong.config).contains("- admin.example.com").doesNotContain("admin-api", "admin-web");

        worker.runOnce();
        assertThat(kong.config).contains("name: admin-api", "name: admin-web", "url: http://admin-web:8080\n");
        assertThat(call(HttpMethod.GET, "/api/v1/system/status", null)).bodyJson()
                .isLenientlyEqualTo("{\"data\":{\"inSync\":true}}");

        int loads = kong.loads;
        reconcile();
        reconcile();
        assertThat(kong.loads).as("不重复下发").isEqualTo(loads);
    }

    @Test
    void frontendCannotBeUsedAsUpstream() {
        assertThat(createUpstream("a", "admin-web:8080")).hasStatus(422);
        assertThat(createUpstream("a", "fairylandfuture-gateway-admin-web:8080")).hasStatus(422);
    }

    @Test
    void logsWhoServesThePages(CapturedOutput output) {
        adminDomain.run(null);
        assertThat(output).contains("页面由 http://admin-web:8080 提供");
    }
}
