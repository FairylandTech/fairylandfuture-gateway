package com.fairylandfuture.gateway.application.service;

import com.fairylandfuture.gateway.IntegrationTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.test.context.TestPropertySource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@TestPropertySource(properties = {
        "gateway.admin-domain=Admin.Example.com", "gateway.admin-allow=203.0.113.0/24, 198.51.100.7"})
class AdminHostTest extends IntegrationTest {

    private static final String DOMAIN = "admin.example.com";

    @Autowired
    CertificateIssuer worker;
    @Autowired
    AdminHostInitializer adminDomain;

    @AfterEach
    void cleanUp() { // 其他测试类没有设置管理域名
        jdbc.sql("delete from certificates").update();
    }

    @Test
    void opensAfterCertificateIsIssued() {
        reconcile();
        assertThat(kong.config).contains("- " + DOMAIN).doesNotContain("admin-api");
        assertThat(call(HttpMethod.GET, "/api/v1/system/status", null)).bodyJson().isLenientlyEqualTo("""
                {"data":{"adminDomain":{"domain":"admin.example.com","allow":["203.0.113.0/24","198.51.100.7"],
                 "certificate":null}}}""");

        worker.runOnce();

        assertThat(kong.config).contains("name: admin-api", "ip-restriction", "- 198.51.100.7");
        assertThat(call(HttpMethod.GET, "/api/v1/system/status", null)).bodyJson().isLenientlyEqualTo("""
                {"data":{"inSync":true,"adminDomain":{"certificate":{"domain":"admin.example.com","state":"ACTIVE"}}}}""");
    }

    @Test
    void sitesCannotUseAdminDomain() {
        createUpstream("a", "a:80");
        assertThat(createSite("ADMIN.example.com", "/", "a")).hasStatus(409).bodyText().contains("保留");
        createSite("a.example.com", "/", "a");
        assertThat(call(HttpMethod.PUT, "/api/v1/sites/1", site(DOMAIN, "/", "a"))).hasStatus(409);
    }

    @Test
    void deletingSitesKeepsAdminCertificate() {
        createUpstream("a", "a:80");
        createSite("a.example.com", "/", "a");
        worker.runOnce();
        assertThat(count("certificates")).isEqualTo(2);
        call(HttpMethod.DELETE, "/api/v1/sites/1", null);
        assertThat(jdbc.sql("select domain from certificates").query(String.class).list()).containsExactly(DOMAIN);
        assertThat(kong.config).contains("name: admin-api");
    }

    @Test
    void retriesFailedCertificate() {
        acme.unreachable.add(DOMAIN);
        worker.runOnce();
        assertThat(kong.config).doesNotContain("admin-api");
        assertThat(retry()).hasStatus(409);
        jdbc.sql("update certificates set last_attempt_at = now() - interval '16 minutes'").update();
        acme.unreachable.clear();
        assertThat(retry()).hasStatusOk();
        worker.runOnce();
        assertThat(kong.config).contains("admin-api");
    }

    @Test
    void refusesToStartWhenSiteUsesTheDomain() {
        createUpstream("a", "a:80");
        createSite("a.example.com", "/", "a");
        jdbc.sql("insert into site_domains (domain, site_id, position) values (?, 1, 1)").param(DOMAIN).update();
        assertThatThrownBy(() -> adminDomain.run(null)).hasMessageContaining("测试站点").hasMessageContaining(DOMAIN);
    }

    @Test
    void removesCertificateOfPreviousAdminDomain() {
        worker.runOnce();
        jdbc.sql("insert into certificates (domain) values ('old-admin.example.com')").update();
        adminDomain.run(null);
        assertThat(jdbc.sql("select domain from certificates").query(String.class).list()).containsExactly(DOMAIN);
    }

    @Test
    void logsClientIpForwardedByKong() {
        mvc.post().uri("/api/v1/users").header("Authorization", "Bearer " + KEY).header("X-Real-IP", "203.0.113.9")
                .exchange();
        mvc.post().uri("/api/v1/users").header("Authorization", "Bearer " + KEY).header("X-Real-IP", "203.0.113.9")
                .with(request -> {
                    request.setRemoteAddr("172.30.0.1");
                    return request;
                }).exchange();
        assertThat(jdbc.sql("select ip from audit_logs order by id").query(String.class).list())
                .containsExactly("203.0.113.9", "172.30.0.1");
    }

    private org.springframework.test.web.servlet.assertj.MvcTestResult retry() {
        return call(HttpMethod.POST, "/api/v1/system/certificate/retry", null);
    }
}
