package com.fairylandfuture.gateway.application.service;

import com.fairylandfuture.gateway.IntegrationTest;
import com.fairylandfuture.gateway.common.enums.CertificateState;
import com.fairylandfuture.gateway.domain.repository.CertificateRepository;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 总览和跨站点的证书列表。权限见 AccessTest。
 */
class OverviewTest extends IntegrationTest {

    /**
     * 已经签发过的证书。后面接上到期时间与现在的差。
     */
    private static final String ISSUED =
            "directory = 'acme://test', chain = 'C', private_key = '\\x00', expires_at = now() ";

    @Autowired
    CertificateRepository certificates;

    private static String text(MvcTestResult result) {
        return new String(result.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8);
    }

    @BeforeEach
    void upstream() {
        createUpstream("a", "a:80");
    }

    /**
     * 管理域名的证书不属于任何站点,不会随站点一起清空。
     */
    @AfterEach
    void removeAdminDomainCertificates() {
        jdbc.sql("delete from certificates where site_domain is null").update();
    }

    @Test
    void emptyGatewayHasZeroCounts() {
        assertThat(overview()).hasStatusOk().bodyJson().isLenientlyEqualTo("""
                {"data":{"sites":0,"domains":0,"upstreams":1,"certificates":
                {"active":0,"pending":0,"failed":0,"expired":0,"renewalFailing":0,"waitingDns":0}}}""");
        assertThat(domains()).isEmpty();

        addSite("没有域名", "only.example.com");
        assertThat(call(HttpMethod.DELETE, "/api/v1/sites/1/domains/only.example.com", null)).hasStatus(204);
        assertThat(overview()).bodyJson().isLenientlyEqualTo("""
                {"data":{"sites":1,"domains":0,"certificates":{"active":0,"pending":0,"failed":0,"expired":0}}}""");
    }

    @Test
    void countsAndFiltersByState() {
        addSite("证书状态", "active.example.com", "renewing.example.com", "expired.example.com",
                "silent.example.com", "failed.example.com", "waiting.example.com", "pending.example.com",
                "fresh.example.com");
        certificate("active.example.com", ISSUED + "+ interval '30 days'");
        certificate("renewing.example.com", ISSUED + "+ interval '5 days', last_error = '续期失败'");
        certificate("expired.example.com", ISSUED + "- interval '1 day', last_error = '续期失败'");
        // 关闭证书签发后过期的证书没有失败记录
        certificate("silent.example.com", ISSUED + "- interval '1 day'");
        certificate("failed.example.com", "last_error = '连接被拒绝', failures = 1");
        certificate("waiting.example.com", "last_error = '域名解析到 198.51.100.7', waiting_dns = true");
        // 刚绑定的域名还没有证书的记录
        jdbc.sql("delete from certificates where domain = 'fresh.example.com'").update();
        int loads = kong.loads;

        assertThat(overview()).hasStatusOk().bodyJson().isLenientlyEqualTo("""
                {"data":{"sites":1,"domains":8,"upstreams":1,"certificates":
                {"active":2,"pending":3,"failed":1,"expired":2,"renewalFailing":1,"waitingDns":1}}}""");

        assertThat(domains()).hasSize(8);
        assertThat(domains("state", "ACTIVE"))
                .containsExactlyInAnyOrder("active.example.com", "renewing.example.com");
        assertThat(domains("state", "PENDING"))
                .containsExactlyInAnyOrder("waiting.example.com", "pending.example.com", "fresh.example.com");
        assertThat(domains("state", "FAILED")).containsExactly("failed.example.com");
        assertThat(domains("state", "EXPIRED"))
                .containsExactlyInAnyOrder("expired.example.com", "silent.example.com");
        for (CertificateState state : CertificateState.values()) {
            List<String> states = JsonPath.read(text(search("state", state.name())), "$.data[*].state");
            assertThat(states).as("筛选用的规则与返回的 state 一致").isNotEmpty().containsOnly(state.name());
        }

        assertThat(domains("attention", "true")).containsExactlyInAnyOrder("renewing.example.com",
                "expired.example.com", "silent.example.com", "failed.example.com", "waiting.example.com");
        assertThat(domains("attention", "true", "state", "PENDING")).containsExactly("waiting.example.com");
        assertThat(domains("attention", "false")).hasSize(8);

        assertThat(search("q", "fresh")).bodyJson().isLenientlyEqualTo("""
                {"data":[{"domain":"fresh.example.com","state":"PENDING","expiresAt":null,"nextAttemptAt":null,
                "lastError":null}]}""");
        assertThat(search("q", "waiting")).bodyJson()
                .extractingPath("$.data[0].lastError").isEqualTo("域名解析到 198.51.100.7");
        assertThat(kong.loads).as("只查询,不下发配置").isEqualTo(loads);
        assertThat(count("audit_logs")).as("查询不记入操作日志").isEqualTo(2);
    }

    @Test
    void listsNewestDomainsFirstWithTheirSite() {
        addSite("第一个", "a1.example.com", "a2.example.com");
        addSite("第二个", "b1.example.com");

        MvcTestResult result = search();

        List<Integer> ids = JsonPath.read(text(result), "$.data[*].id");
        assertThat(ids).hasSize(3).doesNotHaveDuplicates().isSortedAccordingTo(Comparator.reverseOrder());
        List<Integer> siteIds = JsonPath.read(text(result), "$.data[*].siteId");
        assertThat(siteIds).containsExactly(2, 1, 1);
        assertThat(result).bodyJson().extractingPath("$.data[0]").asMap()
                .containsEntry("siteName", "第二个").containsEntry("owner", "admin")
                .containsEntry("domain", "b1.example.com").containsEntry("state", "PENDING");
    }

    @Test
    void pagesWithBeforeAndLimit() {
        addSite("分页", "p1.example.com", "p2.example.com", "p3.example.com", "p4.example.com", "p5.example.com");
        List<String> seen = new ArrayList<>();
        List<Integer> sizes = new ArrayList<>();
        String before = String.valueOf(Long.MAX_VALUE);
        for (int page = 0; page < 4; page++) {
            String body = text(search("limit", "2", "before", before));
            List<String> names = JsonPath.read(body, "$.data[*].domain");
            sizes.add(names.size());
            seen.addAll(names);
            if (!names.isEmpty()) {
                before = String.valueOf((Object) JsonPath.read(body, "$.data[-1].id"));
            }
        }

        assertThat(sizes).containsExactly(2, 2, 1, 0);
        assertThat(seen).containsExactlyInAnyOrder("p1.example.com", "p2.example.com", "p3.example.com",
                "p4.example.com", "p5.example.com");
        assertThat(domains("limit", "0")).as("至少返回一条").hasSize(1);
        assertThat(domains("limit", "100000")).hasSize(5);
        assertThat(domains("before", "0")).isEmpty();
        assertThat(search("limit", "many")).hasStatus(400);
    }

    @Test
    void searchesDomainsLiterally() {
        addSite("搜索", "shop.example.com", "a-b.example.com", "other.example.net");

        assertThat(domains("q", "shop")).containsExactly("shop.example.com");
        assertThat(domains("q", "  SHOP.Example ")).as("去掉首尾空格,不区分大小写").containsExactly("shop.example.com");
        assertThat(domains("q", "example")).hasSize(3);
        assertThat(domains("q", "example.net", "state", "PENDING")).containsExactly("other.example.net");
        assertThat(domains("q", "")).as("没有内容时不限制").hasSize(3);
        assertThat(domains("q", "   ")).hasSize(3);
        // 通配符按字面匹配。不转义的话,_ 会匹配 a-b 里的连字符,% 会匹配全部,结尾的反斜杠会让查询出错
        assertThat(domains("q", "a_b")).isEmpty();
        assertThat(domains("q", "%")).isEmpty();
        assertThat(domains("q", "\\")).isEmpty();
        assertThat(domains("q", "missing")).isEmpty();

        assertThat(search("q", "a".repeat(253))).hasStatusOk();
        assertThat(search("q", "a".repeat(254))).hasStatus(422)
                .bodyJson().extractingPath("$.errorCode").isEqualTo("VALIDATION_FAILED");
        assertThat(search("state", "UNKNOWN")).hasStatus(400);
    }

    @Test
    void doesNotIncludeTheAdminDomainCertificate() {
        addSite("站点", "www.example.com");
        jdbc.sql("insert into certificates (domain, last_error) values ('gw.example.com', '签发失败')").update();

        assertThat(overview()).bodyJson().isLenientlyEqualTo("""
                {"data":{"sites":1,"domains":1,"certificates":{"active":0,"pending":1,"failed":0,"expired":0}}}""");
        assertThat(domains()).containsExactly("www.example.com");
        assertThat(domains("attention", "true")).isEmpty();
        assertThat(domains("q", "gw")).isEmpty();
    }

    /**
     * 证书的记录平时由后台任务建立,这里直接建立,再用 {@link #certificate} 改成需要的状态。
     */
    private void addSite(String name, String... domains) {
        String body = """
                {"name":"%s","domains":["%s"],"rules":[{"path":"/","type":"PROXY","upstream":"a"}]}"""
                .formatted(name, String.join("\",\"", domains));
        assertThat(call(HttpMethod.POST, "/api/v1/sites", body)).hasStatus(201);
        certificates.createMissing(null);
    }

    private void certificate(String domain, String assignments) {
        assertThat(jdbc.sql("update certificates set " + assignments + " where domain = ?").param(domain).update())
                .as(domain).isOne();
    }

    private MvcTestResult overview() {
        return call(HttpMethod.GET, "/api/v1/overview", null);
    }

    /**
     * 参数成对填写:名称、值。
     */
    private MvcTestResult search(String... params) {
        var request = mvc.get().uri("/api/v1/certificates").header("Authorization", "Bearer " + KEY);
        for (int i = 0; i < params.length; i += 2) {
            request = request.param(params[i], params[i + 1]);
        }
        return request.exchange();
    }

    private List<String> domains(String... params) {
        MvcTestResult result = search(params);
        assertThat(result).hasStatusOk();
        return JsonPath.read(text(result), "$.data[*].domain");
    }
}
