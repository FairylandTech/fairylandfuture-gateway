package com.fairylandfuture.gateway.interfaces.web.security;

import com.fairylandfuture.gateway.application.contract.command.AuditCommand;
import com.fairylandfuture.gateway.application.contract.command.CertificateQuery;
import com.fairylandfuture.gateway.application.contract.command.SiteCommand;
import com.fairylandfuture.gateway.application.contract.result.audit.AuditLogResult;
import com.fairylandfuture.gateway.application.contract.result.overview.OverviewResult;
import com.fairylandfuture.gateway.application.contract.result.search.SearchResult;
import com.fairylandfuture.gateway.application.contract.result.site.SiteResult;
import com.fairylandfuture.gateway.application.contract.result.site.SiteResult.RuleResult;
import com.fairylandfuture.gateway.application.contract.result.user.ApiKeyResult;
import com.fairylandfuture.gateway.application.contract.result.user.CreatedApiKey;
import com.fairylandfuture.gateway.application.contract.result.user.UserResult;
import com.fairylandfuture.gateway.application.contract.shared.CurrentUser;
import com.fairylandfuture.gateway.application.contract.shared.RateLimitSetting;
import com.fairylandfuture.gateway.application.port.AuditNotes;
import com.fairylandfuture.gateway.common.enums.CertificateState;
import com.fairylandfuture.gateway.common.enums.SiteRuleType;
import com.fairylandfuture.gateway.common.enums.UserRole;
import com.fairylandfuture.gateway.common.exception.DomainException;
import com.fairylandfuture.gateway.interfaces.WebLayerTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * 认证、普通用户的权限和操作日志里由接口层负责的部分。
 * 按所有者过滤数据、密钥是否有效、谁能把站点交给别人都由应用层决定,这里只验证调用方和请求的内容原样交给了它。
 * 每个接口普通用户能不能访问,见 EndpointAccessTest。
 */
class AccessTest extends WebLayerTest {

    private static final CurrentUser BOB = user(3, "bob");
    private static final String SITE = """
            {"name":"测试站点","domains":["a.example.com"],"rules":[{"path":"/","type":"PROXY","upstream":"web"}]}""";

    /**
     * 接口层自己的实现,应用层通过它为操作日志补充说明。
     */
    @Autowired
    AuditNotes notes;

    private static SiteResult site(long id, String owner, String domain) {
        return new SiteResult(id, "测试站点", owner, List.of(domain), true, List.of(), List.of(),
                List.of(new RuleResult(id, "/", SiteRuleType.PROXY, "web", false, null, false, null, null, null)),
                null, null, Instant.parse("2026-01-01T00:00:00Z"), Instant.parse("2026-01-02T00:00:00Z"));
    }

    private static String message(MvcTestResult result) {
        return read(result, "$.message");
    }

    private static String errorCode(MvcTestResult result) {
        return read(result, "$.errorCode");
    }

    // ---------- 认证 ----------

    @Test
    void requestsWithoutAValidKeyAreRejected() {
        List<MvcTestResult> results = List.of(
                mvc.get().uri("/api/v1/sites").exchange(),
                mvc.get().uri("/api/v1/sites").header("Authorization", "Basic " + keyOf(ADMIN)).exchange(),
                mvc.get().uri("/api/v1/sites").header("Authorization", "Bearer wrong").exchange());

        assertThat(results).allSatisfy(result -> {
            assertThat(result).hasStatus(401).headers().hasValue("WWW-Authenticate", "Bearer");
            assertThat(result).bodyJson().isLenientlyEqualTo("""
                    {"code":401,"errorCode":"UNAUTHORIZED","data":null}""");
        });
        verifyNoInteractions(sites);
    }

    /**
     * 每个请求都重新向应用层查询调用方,所以修改角色、停用用户、删除密钥和密钥过期都立即生效。
     */
    @Test
    void roleChangesApplyImmediately() {
        String key = keyOf(USER);
        assertThat(callWithKey(key, HttpMethod.GET, "/api/v1/users", null)).hasStatus(403);

        given(authentication.authenticate(key))
                .willReturn(Optional.of(new CurrentUser(USER.getUserId(), USER.getName(), UserRole.ADMIN, null)));
        assertThat(callWithKey(key, HttpMethod.GET, "/api/v1/users", null)).hasStatusOk();

        given(authentication.authenticate(key)).willReturn(Optional.of(USER));
        assertThat(callWithKey(key, HttpMethod.GET, "/api/v1/users", null)).hasStatus(403);

        given(authentication.authenticate(key)).willReturn(Optional.empty());
        assertThat(callWithKey(key, HttpMethod.GET, "/api/v1/me", null)).hasStatus(401);
    }

    @Test
    void meDescribesTheCaller() {
        assertThat(call(HttpMethod.GET, "/api/v1/me", null)).hasStatusOk().bodyJson()
                .isLenientlyEqualTo("{\"data\":{\"id\":1,\"name\":\"admin\",\"role\":\"ADMIN\"}}");
        assertThat(callAs(USER, HttpMethod.GET, "/api/v1/me", null)).hasStatusOk().bodyJson()
                .isLenientlyEqualTo("{\"data\":{\"id\":2,\"name\":\"alice\",\"role\":\"USER\"}}");
    }

    // ---------- 站点权限 ----------

    @Test
    void usersOnlySeeTheirOwnSites() {
        // 列表不带站点编号,由应用层按调用方过滤
        given(sites.list(same(USER), isNull())).willReturn(List.of(site(1, "alice", "alice.example.com")));
        given(sites.list(same(ADMIN), isNull())).willReturn(
                List.of(site(1, "alice", "alice.example.com"), site(2, "bob", "bob.example.com")));
        assertThat(callAs(USER, HttpMethod.GET, "/api/v1/sites", null)).bodyText().contains("alice.example.com")
                .doesNotContain("bob.example.com");
        assertThat(call(HttpMethod.GET, "/api/v1/sites", null)).bodyText()
                .contains("alice.example.com", "bob.example.com");

        owns(USER, 1);
        given(sites.get(1)).willReturn(site(1, "alice", "alice.example.com"));
        given(sites.get(9)).willThrow(DomainException.siteNotFound(9L));
        assertThat(callAs(USER, HttpMethod.GET, "/api/v1/sites/1", null)).hasStatusOk();

        // 他人的站点和不存在的站点,除编号外没有区别
        MvcTestResult others = callAs(BOB, HttpMethod.GET, "/api/v1/sites/1", null);
        MvcTestResult missing = call(HttpMethod.GET, "/api/v1/sites/9", null);
        assertThat(others).hasStatus(404);
        assertThat(message(others).replace('1', '9')).isEqualTo(message(missing));
        assertThat(errorCode(others)).isEqualTo(errorCode(missing)).isEqualTo("SITE_NOT_FOUND");
        assertThat(text(others)).doesNotContain("alice");
        // 只有 alice 的请求到了应用层
        verify(sites, times(1)).get(1);

        // 编号不是数字时也一样,不透露接口的参数类型
        assertThat(callAs(BOB, HttpMethod.GET, "/api/v1/sites/abc", null)).hasStatus(404).bodyText()
                .contains("\"SITE_NOT_FOUND\"");
    }

    /**
     * 列表和查看单个站点用同一种格式。普通用户的列表读到的内容是否完整,由应用层和仓储验证。
     */
    @Test
    void usersListTheSameContentAsDetails() {
        SiteResult full = new SiteResult(2, "完整", "alice", List.of("a2.example.com", "a1.example.com"), true,
                List.of("203.0.113.0/24"), List.of("203.0.113.9"),
                List.of(new RuleResult(1, "/", SiteRuleType.STATIC, null, null, true, null, null, null, true),
                        new RuleResult(2, "/api/", SiteRuleType.PROXY, "web", false, null, true,
                                new RateLimitSetting(10, 100, null), 90, null)),
                3, "order-1", Instant.parse("2026-01-01T00:00:00Z"), Instant.parse("2026-01-02T00:00:00Z"));
        owns(USER, 2);
        given(sites.list(same(USER), isNull())).willReturn(List.of(full));
        given(sites.list(same(USER), eq("order-1"))).willReturn(List.of(full));
        given(sites.get(2)).willReturn(full);

        List<Object> list = read(callAs(USER, HttpMethod.GET, "/api/v1/sites", null), "$.data");
        Object details = read(callAs(USER, HttpMethod.GET, "/api/v1/sites/2", null), "$.data");
        assertThat(list).containsExactly(details);

        // externalRef 交给应用层查询
        List<Object> own = read(callAs(USER, HttpMethod.GET, "/api/v1/sites?externalRef=order-1", null), "$.data[*].id");
        List<Object> others = read(callAs(BOB, HttpMethod.GET, "/api/v1/sites?externalRef=order-1", null), "$.data");
        assertThat(own).containsExactly(2);
        assertThat(others).isEmpty();
        verify(sites).list(same(BOB), eq("order-1"));
    }

    /**
     * 总览和跨站点的证书列表不带站点编号,拦截器放行,由应用层按调用方过滤。
     */
    @Test
    void usersOnlySeeTheirOwnCertificatesAndCounts() {
        given(overview.overview(same(USER))).willReturn(
                new OverviewResult(1, 1, 1, new OverviewResult.CertificateCounts(0, 1, 0, 0, 0, 0)));

        assertThat(callAs(USER, HttpMethod.GET, "/api/v1/overview", null)).hasStatusOk().bodyJson().isLenientlyEqualTo(
                "{\"data\":{\"sites\":1,\"domains\":1,\"upstreams\":1,\"certificates\":{\"pending\":1}}}");
        assertThat(callAs(USER, HttpMethod.GET, "/api/v1/certificates?q=bob&state=PENDING&attention=true&limit=500",
                null)).hasStatusOk().bodyJson().isLenientlyEqualTo("{\"data\":[]}");

        ArgumentCaptor<CertificateQuery> query = ArgumentCaptor.forClass(CertificateQuery.class);
        verify(certificates).search(same(USER), query.capture());
        assertThat(query.getValue().getKeyword()).isEqualTo("bob");
        assertThat(query.getValue().getState()).isEqualTo(CertificateState.PENDING);
        assertThat(query.getValue().isAttention()).isTrue();
        assertThat(query.getValue().getLimit()).isEqualTo(500);
        assertThat(query.getValue().getBefore()).as("没有传时从最新的开始").isEqualTo(Long.MAX_VALUE);
    }

    /**
     * 搜索也由应用层按调用方过滤。普通用户没有用户这一类,返回 null 而不是空列表。
     */
    @Test
    void usersOnlySearchTheirOwnSites() {
        given(search.search(same(USER), eq("bob"), eq(5))).willReturn(new SearchResult(
                new SearchResult.Group<>(List.of(), false), new SearchResult.Group<>(List.of(), false), null));
        given(search.search(same(ADMIN), eq("bob"), eq(5))).willReturn(new SearchResult(
                new SearchResult.Group<>(List.of(new SearchResult.SiteHit(2, "测试站点", "bob", null, 1,
                        "bob.example.com", 1)), false),
                new SearchResult.Group<>(List.of(), false),
                new SearchResult.Group<>(List.of(new UserResult(3, "bob", UserRole.USER, true, Instant.EPOCH)),
                        false)));

        assertThat(callAs(USER, HttpMethod.GET, "/api/v1/search?q=bob", null)).hasStatusOk().bodyJson()
                .isLenientlyEqualTo("""
                        {"data":{"sites":{"items":[]},"upstreams":{"items":[]},"users":null}}""");
        assertThat(call(HttpMethod.GET, "/api/v1/search?q=bob", null)).hasStatusOk().bodyJson().isLenientlyEqualTo("""
                {"data":{"sites":{"items":[{"owner":"bob","matchedDomain":"bob.example.com"}]},
                "users":{"items":[{"name":"bob"}]}}}""");
        assertThat(callAs(USER, HttpMethod.GET, "/api/v1/search", null)).as("没有带 q").hasStatus(400);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/v1/sites/%31", "/api/v1/sites/01", "/api/v1/sites/+1", "/api/v1/sites/1/",
            "/api/v1//sites/1", "/api/v1/me/../users", "/api/v1/sites/1;a=b", "/api/v1/upstreams/../users",
            "/api/v1/%75sers", "/API/v1/users"})
    void unusualPathsDoNotBypassChecks(String uri) {
        // alice 的站点和用户列表都在,绕过检查就会读到
        given(sites.get(anyLong())).willReturn(site(1, "alice", "alice.example.com"));
        given(users.list()).willReturn(List.of(new UserResult(2, "alice", UserRole.USER, true, Instant.EPOCH)));

        MvcTestResult result = mvc.get().uri(URI.create(uri)).header("Authorization", "Bearer " + keyOf(BOB))
                .exchange();

        assertThat(result.getResponse().getStatus()).isBetween(400, 499);
        assertThat(text(result)).doesNotContain("alice");
    }

    @Test
    void ownersManageTheirSites() {
        owns(USER, 1);
        given(sites.update(same(USER), eq(1L), any())).willReturn(site(1, "alice", "a.example.com"));

        assertThat(callAs(USER, HttpMethod.PUT, "/api/v1/sites/1", SITE)).hasStatusOk()
                .bodyJson().isLenientlyEqualTo("{\"data\":{\"owner\":\"alice\"}}");
        assertThat(callAs(USER, HttpMethod.DELETE, "/api/v1/sites/1", null)).hasStatus(204);
        verify(sites).delete(1);

        // 别人的站点:请求到不了应用层
        assertThat(callAs(BOB, HttpMethod.PUT, "/api/v1/sites/1", SITE)).hasStatus(404);
        assertThat(callAs(BOB, HttpMethod.DELETE, "/api/v1/sites/1", null)).hasStatus(404);
        verify(sites, never()).update(same(BOB), anyLong(), any());
        verify(sites, times(1)).delete(anyLong());
    }

    /**
     * 请求里的 owner 原样交给应用层,由它决定普通用户能不能指定别人。没有传时为 null,表示不变。
     */
    @Test
    void onlyAdminsTransferSites() {
        owns(USER, 1);
        String toBob = SITE.replaceFirst("\\{", "{\"owner\":\"bob\",");
        given(sites.update(same(USER), eq(1L), argThat(command -> "bob".equals(command.getOwner()))))
                .willThrow(DomainException.forbidden("只有管理员可以把站点交给其他用户"));
        given(sites.update(same(ADMIN), eq(1L), any())).willReturn(site(1, "bob", "a.example.com"));

        assertThat(callAs(USER, HttpMethod.PUT, "/api/v1/sites/1", toBob)).hasStatus(403);
        assertThat(call(HttpMethod.PUT, "/api/v1/sites/1", toBob)).hasStatusOk()
                .bodyJson().isLenientlyEqualTo("{\"data\":{\"owner\":\"bob\"}}");
        assertThat(call(HttpMethod.PUT, "/api/v1/sites/1", SITE)).hasStatusOk();

        ArgumentCaptor<SiteCommand> commands = ArgumentCaptor.forClass(SiteCommand.class);
        verify(sites, times(2)).update(same(ADMIN), eq(1L), commands.capture());
        assertThat(commands.getAllValues()).extracting(SiteCommand::getOwner).containsExactly("bob", null);
    }

    // ---------- 用户和密钥 ----------

    @Test
    void validatesUsers() {
        assertThat(call(HttpMethod.POST, "/api/v1/users", "{\"name\":\"A b\",\"role\":\"USER\"}")).hasStatus(422);
        assertThat(call(HttpMethod.POST, "/api/v1/users", "{\"name\":\"x\",\"role\":\"ROOT\"}")).hasStatus(400);
        verifyNoInteractions(users);

        // 重名和不存在要查数据库,由应用层发现
        given(users.create("alice", UserRole.USER)).willThrow(DomainException.conflict("用户名已存在:alice"));
        given(users.get(99)).willThrow(DomainException.notFound("用户不存在:99"));
        assertThat(call(HttpMethod.POST, "/api/v1/users", "{\"name\":\"alice\",\"role\":\"USER\"}")).hasStatus(409);
        assertThat(call(HttpMethod.GET, "/api/v1/users/99", null)).hasStatus(404);
    }

    /**
     * 普通用户可以管理 API Key。应用层收到调用方,由它保证只能删除自己的、有效期不超过当前使用的密钥。
     */
    @Test
    void usersManageTheirOwnKeys() {
        Instant expiresAt = Instant.parse("2099-12-31T00:00:00Z");
        given(apiKeys.create(same(USER), eq(2L), eq("ci"), eq(expiresAt)))
                .willReturn(new CreatedApiKey(5, "ci", "gwk_0123456789abcdef", expiresAt));
        given(apiKeys.list(2)).willReturn(List.of(
                new ApiKeyResult(5, "ci", "gwk_012345", Instant.parse("2026-01-01T00:00:00Z"), expiresAt, null)));
        willThrow(DomainException.notFound("API Key 不存在:5")).given(apiKeys).delete(same(BOB), eq(5L));

        assertThat(callAs(USER, HttpMethod.POST, "/api/v1/api-keys",
                "{\"name\":\"ci\",\"expiresAt\":\"2099-12-31T00:00:00Z\"}")).hasStatus(201).bodyJson()
                .isLenientlyEqualTo("""
                        {"data":{"id":5,"name":"ci","key":"gwk_0123456789abcdef",
                         "expiresAt":"2099-12-31T00:00:00Z"}}""");
        assertThat(callAs(USER, HttpMethod.GET, "/api/v1/api-keys", null)).hasStatusOk().bodyJson()
                .isLenientlyEqualTo("""
                        {"data":[{"id":5,"name":"ci","prefix":"gwk_012345","lastUsedAt":null}]}""");

        assertThat(callAs(BOB, HttpMethod.DELETE, "/api/v1/api-keys/5", null)).hasStatus(404);
        assertThat(callAs(USER, HttpMethod.DELETE, "/api/v1/api-keys/5", null)).hasStatus(204);
        verify(apiKeys).delete(same(USER), eq(5L));
    }

    // ---------- 操作日志 ----------

    @Test
    void recordsChangesIncludingRejectedOnes() {
        owns(USER, 1);
        given(sites.create(same(USER), any())).willReturn(site(1, "alice", "a.example.com"));
        // 应用层在删除时补充说明
        willAnswer(_ -> {
            notes.note("站点 测试站点(a.example.com),所有者 alice");
            return null;
        }).given(sites).delete(1);

        callAs(USER, HttpMethod.POST, "/api/v1/sites", SITE);
        callAs(BOB, HttpMethod.DELETE, "/api/v1/sites/1", null);
        callAs(USER, HttpMethod.DELETE, "/api/v1/sites/1", null);
        callAs(USER, HttpMethod.GET, "/api/v1/sites", null);
        callWithKey("wrong", HttpMethod.DELETE, "/api/v1/sites/1", null);

        // 查询不记录。没有通过认证的不知道是谁,只在访问日志里
        ArgumentCaptor<AuditCommand> entries = ArgumentCaptor.forClass(AuditCommand.class);
        verify(audit, times(3)).record(entries.capture());
        assertThat(entries.getAllValues()).extracting(AuditCommand::getUserName, AuditCommand::getMethod,
                        AuditCommand::getPath, AuditCommand::getStatus, AuditCommand::getDetail, AuditCommand::getIp)
                .containsExactly(
                        tuple("alice", "POST", "/api/v1/sites", 201, null, "127.0.0.1"),
                        tuple("bob", "DELETE", "/api/v1/sites/1", 404, null, "127.0.0.1"),
                        tuple("alice", "DELETE", "/api/v1/sites/1", 204, "站点 测试站点(a.example.com),所有者 alice",
                                "127.0.0.1"));
    }

    @Test
    void auditLogsAreReadInPages() {
        given(audit.findBefore(Long.MAX_VALUE, 100)).willReturn(List.of(new AuditLogResult(7,
                Instant.parse("2026-01-01T00:00:00Z"), "alice", "DELETE", "/api/v1/sites/1", 204, "站点 测试站点",
                "127.0.0.1")));

        assertThat(call(HttpMethod.GET, "/api/v1/audit-logs", null)).hasStatusOk().bodyJson().isLenientlyEqualTo("""
                {"data":[{"id":7,"createdAt":"2026-01-01T00:00:00Z","user":"alice","method":"DELETE",
                  "path":"/api/v1/sites/1","status":204,"detail":"站点 测试站点","ip":"127.0.0.1"}]}""");
        assertThat(call(HttpMethod.GET, "/api/v1/audit-logs?limit=1&before=7", null)).hasStatusOk();
        verify(audit).findBefore(7, 1);
    }

    /**
     * 操作日志的内容只来自请求行和应用层的说明,认证用的密钥和刚创建的密钥都不会进去。
     */
    @Test
    void neverLogsKeys() {
        given(apiKeys.create(same(USER), eq(2L), eq("ci"), isNull())).willAnswer(_ -> {
            notes.note("API Key ci(gwk_012345…)");
            return new CreatedApiKey(5, "ci", "gwk_0123456789abcdef", null);
        });

        assertThat(callAs(USER, HttpMethod.POST, "/api/v1/api-keys", "{\"name\":\"ci\"}")).hasStatus(201);

        ArgumentCaptor<AuditCommand> entry = ArgumentCaptor.forClass(AuditCommand.class);
        verify(audit).record(entry.capture());
        assertThat(entry.getValue().getDetail()).isEqualTo("API Key ci(gwk_012345…)");
        assertThat(String.join(" ", entry.getValue().getUserName(), entry.getValue().getMethod(),
                entry.getValue().getPath(), entry.getValue().getDetail(), entry.getValue().getIp()))
                .doesNotContain(keyOf(USER), "gwk_0123456789abcdef");
    }

    /**
     * X-Real-IP 可以随意填写,只有 Kong 转发来的才采用。
     */
    @Test
    void recordsClientIpForwardedByKongOnly() {
        for (String remoteAddress : List.of(KONG_ADDRESS, "172.30.0.1")) {
            request(ADMIN, HttpMethod.DELETE, "/api/v1/upstreams/1").header("X-Real-IP", "203.0.113.9")
                    .with(request -> {
                        request.setRemoteAddr(remoteAddress);
                        return request;
                    }).exchange();
        }

        ArgumentCaptor<AuditCommand> entries = ArgumentCaptor.forClass(AuditCommand.class);
        verify(audit, times(2)).record(entries.capture());
        assertThat(entries.getAllValues()).extracting(AuditCommand::getIp).containsExactly("203.0.113.9", "172.30.0.1");
    }
}
