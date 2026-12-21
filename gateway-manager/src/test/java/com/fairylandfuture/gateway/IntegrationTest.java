package com.fairylandfuture.gateway;

import com.fairylandfuture.gateway.application.publish.ConfigPublisher;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 完整的应用,加上真实的 Postgres、模拟的 Kong 和证书机构。所有子类共用一个实例。
 */
@SpringBootTest
@AutoConfigureMockMvc
public abstract class IntegrationTest {

    protected static final String KEY = "test-admin-key-0123456789-0123456789";
    protected static final Path configDir;
    protected static final FakeKong kong;
    protected static final FakeAcme acme;
    private static final EmbeddedPostgres postgres;

    static {
        try {
            configDir = Files.createTempDirectory("gateway-test");
            postgres = EmbeddedPostgres.start();
            kong = new FakeKong();
            acme = new FakeAcme();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Autowired
    protected MockMvcTester mvc;
    @Autowired
    protected JdbcClient jdbc;
    @Autowired
    protected ConfigPublisher publisher;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> postgres.getJdbcUrl("postgres", "postgres"));
        registry.add("spring.datasource.username", () -> "postgres");
        registry.add("spring.datasource.hikari.connection-timeout", () -> "2000"); // 连接泄漏时尽快失败
        registry.add("gateway.admin-key", () -> KEY);
        registry.add("gateway.master-key", () -> "0123456789abcdef".repeat(4));
        registry.add("gateway.kong-admin-url", kong::url);
        registry.add("gateway.kong-config-file", IntegrationTest::kongYml);
        registry.add("gateway.sites-dir", IntegrationTest::sitesDir);
        registry.add("gateway.release.max-upload", () -> "1MB");
        registry.add("gateway.release.max-extracted", () -> "2MB");
        registry.add("gateway.release.max-files", () -> "10");
        registry.add("gateway.release.keep", () -> "3");
        registry.add("gateway.acme.directory", acme::directory);
        registry.add("gateway.acme.terms-agreed", () -> "true");
        // 测试里手动触发定时任务
        registry.add("gateway.reconcile-initial-delay", () -> "1h");
        registry.add("gateway.acme.check-interval", () -> "1h");
    }

    protected static String upstream(String name, String target) {
        return """
                {"name":"%s","targets":["%s"]}""".formatted(name, target);
    }

    protected static String site(String domain, String path, String upstream) {
        return """
                {"name":"测试站点","domains":["%s"],"rules":[{"path":"%s","type":"PROXY","upstream":"%s"}]}"""
                .formatted(domain, path, upstream);
    }

    protected static Path kongYml() {
        return configDir.resolve("kong.yml");
    }

    protected static Path sitesDir() {
        return configDir.resolve("sites");
    }

    @BeforeEach
    void reset() throws IOException {
        jdbc.sql("truncate sites, upstreams, acme_accounts, acme_challenges, retained_certificates restart identity cascade").update();
        jdbc.sql("delete from users where id > 1").update();
        jdbc.sql("truncate audit_logs, api_keys restart identity").update();
        kong.reset();
        acme.reset();
        // 像证书机构一样访问验证地址,不带密钥
        acme.visitor = path -> {
            MvcTestResult result = mvc.get().uri(path).exchange();
            return result.getResponse().getStatus() + " " + result.getResponse().getContentAsString();
        };
        Files.deleteIfExists(kongYml());
    }

    protected MvcTestResult createUpstream(String name, String target) {
        return call(HttpMethod.POST, "/api/v1/upstreams", upstream(name, target));
    }

    protected MvcTestResult createSite(String domain, String path, String upstream) {
        return call(HttpMethod.POST, "/api/v1/sites", site(domain, path, upstream));
    }

    protected MvcTestResult call(HttpMethod method, String uri, String body) {
        return callAs(KEY, method, uri, body);
    }

    protected MvcTestResult callAs(String key, HttpMethod method, String uri, String body) {
        var request = mvc.method(method).uri(uri).header("Authorization", "Bearer " + key);
        if (body != null) {
            request = request.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        MvcTestResult result = request.exchange();
        int status = result.getResponse().getStatus();
        if (status != 204) {
            assertThat(result).as("code 与 HTTP 状态码相同").bodyJson().extractingPath("$.code").isEqualTo(status);
        }
        return result;
    }

    protected void reconcile() {
        publisher.reconcile();
    }

    protected int count(String table) {
        return jdbc.sql("select count(*) from " + table).query(Integer.class).single();
    }
}
