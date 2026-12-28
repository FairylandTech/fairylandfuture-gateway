package com.fairylandfuture.gateway.application.service;

import com.fairylandfuture.gateway.application.contract.command.SiteCommand;
import com.fairylandfuture.gateway.application.contract.command.SiteCommand.RuleCommand;
import com.fairylandfuture.gateway.application.contract.result.site.SiteResult;
import com.fairylandfuture.gateway.application.testkit.FakeProxyServer;
import com.fairylandfuture.gateway.application.testkit.FakeProxyServer.Mode;
import com.fairylandfuture.gateway.application.testkit.GatewayFixture;
import com.fairylandfuture.gateway.common.enums.ErrorCode;
import com.fairylandfuture.gateway.common.exception.DomainException.Type;
import com.fairylandfuture.gateway.common.exception.ProxyRejectedException;
import com.fairylandfuture.gateway.common.exception.ProxyUnavailableException;
import com.fairylandfuture.gateway.common.trace.Trace;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static com.fairylandfuture.gateway.application.testkit.Commands.proxy;
import static com.fairylandfuture.gateway.application.testkit.Commands.site;
import static com.fairylandfuture.gateway.application.testkit.Commands.staticFiles;
import static com.fairylandfuture.gateway.application.testkit.DomainAssertions.assertRejected;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 新建、修改和删除站点时的校验、出错后的回滚、操作日志的说明和日志。
 * 规则的编号见 SiteRuleTest,访问控制见 ProtectionTest,所有者见 SiteOwnershipTest,外部标识见 SiteServiceExternalRefTest。
 */
class SiteServiceTest {

    private final GatewayFixture gateway = new GatewayFixture();

    private static SiteCommand proxySite(String... domains) {
        return site(domains[0], proxy("/", "web")).domains(List.of(domains)).build();
    }

    /**
     * 每条为“路径 stripPrefix”。
     */
    private static List<String> stripPrefixes(SiteResult result) {
        return result.getRules().stream().map(rule -> rule.getPath() + " " + rule.getStripPrefix()).toList();
    }

    @BeforeEach
    void createBackend() {
        gateway.createUpstream("web", "web:80");
    }

    private SiteResult update(long siteId, SiteCommand command) {
        return gateway.siteService.update(gateway.admin, siteId, command);
    }

    private SiteResult updateRules(long siteId, RuleCommand.RuleCommandBuilder... rules) {
        return update(siteId, site("a.example.com", rules).build());
    }

    @Test
    void siteMustExist() {
        assertRejected(() -> gateway.siteService.get(9), Type.NOT_FOUND, ErrorCode.SITE_NOT_FOUND)
                .withMessage("站点不存在:9");
        assertRejected(() -> update(9, proxySite("a.example.com")), Type.NOT_FOUND, ErrorCode.SITE_NOT_FOUND);
        assertRejected(() -> gateway.siteService.delete(9), Type.NOT_FOUND, ErrorCode.SITE_NOT_FOUND);
    }

    @Test
    void rejectsTakenDomains() {
        gateway.createSite(proxySite("a.example.com"));
        gateway.createSite(proxySite("c.example.com", "b.example.com"));
        int requests = gateway.proxy.requests.get();

        assertRejected(() -> gateway.createSite(proxySite("x.example.com", "C.example.com", "A.example.com")),
                Type.CONFLICT, ErrorCode.DOMAIN_CONFLICT)
                .withMessage("域名已被占用:a.example.com、c.example.com")
                .satisfies(e -> assertThat(e.getDetails())
                        .isEqualTo(Map.of("domains", List.of("a.example.com", "c.example.com"))));
        assertRejected(() -> update(1, proxySite("a.example.com", "b.example.com")),
                Type.CONFLICT, ErrorCode.DOMAIN_CONFLICT)
                .satisfies(e -> assertThat(e.getDetails()).isEqualTo(Map.of("domains", List.of("b.example.com"))));

        assertThat(gateway.database.sites.size()).isEqualTo(2);
        assertThat(gateway.siteService.get(1).getDomains()).containsExactly("a.example.com");
        assertThat(gateway.proxy.requests.get()).isEqualTo(requests);

        assertThat(update(1, proxySite("a.example.com", "x.example.com")).getDomains())
                .as("自己的域名不算被占用").containsExactly("a.example.com", "x.example.com");
    }

    @Test
    void rejectsInvalidDomains() {
        assertRejected(() -> gateway.createSite(proxySite("bad_name.com")), Type.INVALID, ErrorCode.DOMAIN_INVALID)
                .withMessage("域名格式不正确:bad_name.com")
                .satisfies(e -> assertThat(e.getDetails()).isEqualTo(Map.of("domains", List.of("bad_name.com"))));
        assertRejected(() -> gateway.createSite(proxySite("ok.example.com", "*.example.com")),
                Type.INVALID, ErrorCode.DOMAIN_INVALID)
                .satisfies(e -> assertThat(e.getDetails()).isEqualTo(Map.of("domains", List.of("*.example.com"))));
        assertRejected(() -> gateway.createSite(proxySite("a.example.com", "A.example.com")),
                Type.INVALID, ErrorCode.VALIDATION_FAILED).withMessage("域名重复");

        assertThat(gateway.database.sites.size()).isZero();
    }

    @Test
    void rejectsUnknownUpstream() {
        assertRejected(() -> gateway.createSite("b.example.com", "/", "missing"),
                Type.INVALID, ErrorCode.UPSTREAM_NOT_FOUND)
                .withMessage("后端不存在:missing")
                .satisfies(e -> assertThat(e.getDetails()).isEqualTo(Map.of("upstream", "missing")));
        // 消息里是调用方填写的原文。写进日志前去掉换行,是接口层的事(gateway-interfaces 的 TraceTest)
        assertRejected(() -> gateway.createSite("b.example.com", "/", "x\nforged"),
                Type.INVALID, ErrorCode.UPSTREAM_NOT_FOUND).withMessage("后端不存在:x\nforged");

        gateway.createSite(proxySite("a.example.com"));
        assertRejected(() -> update(1, site("a.example.com", proxy("/", "web"), proxy("/api/", "missing")).build()),
                Type.INVALID, ErrorCode.UPSTREAM_NOT_FOUND);

        assertThat(gateway.database.sites.size()).isEqualTo(1);
        assertThat(gateway.database.rulesOf(1)).hasSize(1);
    }

    /**
     * Kong 没有接受时,数据恢复原样,异常原样抛给调用方,由接口层决定状态码。
     */
    @Test
    void rollsBackWhenKongFails() {
        gateway.createSite(proxySite("a.example.com"));
        String delivered = gateway.proxy.loadedText();

        gateway.proxy.mode = Mode.UNAVAILABLE;
        assertThatThrownBy(() -> gateway.createSite(proxySite("b.example.com")))
                .isInstanceOf(ProxyUnavailableException.class);
        assertThatThrownBy(() -> update(1, proxySite("b.example.com"))).isInstanceOf(ProxyUnavailableException.class);
        assertThatThrownBy(() -> gateway.siteService.delete(1)).isInstanceOf(ProxyUnavailableException.class);
        gateway.proxy.mode = Mode.REJECT;
        assertThatThrownBy(() -> gateway.createSite(proxySite("b.example.com")))
                .isInstanceOf(ProxyRejectedException.class).hasMessage(FakeProxyServer.REJECTION);

        assertThat(gateway.siteService.list(gateway.admin, null)).singleElement()
                .satisfies(site -> assertThat(site.getDomains()).containsExactly("a.example.com"));
        assertThat(gateway.proxy.loadedText()).isEqualTo(delivered);
    }

    /**
     * 操作日志只记录请求行,改的是哪个站点由用例补充。删除时站点已经不在了,所以说明里要有名称、域名和所有者。
     */
    @Test
    void describesTheSiteInTheAuditLog() {
        gateway.createUser("alice");
        gateway.audit.clear();

        gateway.createSite(site("a.example.com", proxy("/", "web")).owner("alice").build());
        update(1, site("b.example.com", proxy("/", "web")).name("改名").build());
        gateway.siteService.delete(1);

        assertThat(gateway.audit.notes()).containsExactly(
                "站点 测试站点(a.example.com),所有者 alice",
                "站点 改名(b.example.com),所有者 alice",
                "站点 改名(b.example.com),所有者 alice");
    }

    /**
     * 用例在调用方的线程里执行,所以一个请求的日志都带着它的 trace id。trace id 由接口层开始。
     */
    @Test
    void logsChangesWithTheTraceIdOfTheCaller() {
        String traceId = Trace.newId();
        try (SiteServiceLogs logs = SiteServiceLogs.capture(); var _ = Trace.start(traceId)) {
            gateway.createSite(proxySite("a.example.com"));
            update(1, proxySite("b.example.com"));
            gateway.siteService.delete(1);

            assertThat(logs.messages()).contains(
                    "站点 1 已创建,域名 a.example.com,所有者 admin",
                    "站点 1 已修改,域名 b.example.com,所有者 admin",
                    "站点 1 已删除");
            assertThat(logs.traceIds()).containsOnly(traceId);
        }
    }

    /**
     * 0.2.1 及以前没有 stripPrefix,那时保存的静态规则按完整的路径查找文件。
     * 升级后修改站点,调用方没有传这个字段时不能改变它,否则网站的文件路径全部失效。
     */
    @Test
    void oldStaticRulesKeepTheirFilePaths() {
        SiteResult created = gateway.createSite(site("a.example.com", staticFiles("/"), staticFiles("/docs/")).build());
        assertThat(stripPrefixes(created)).as("新建的静态规则去掉前缀").containsExactly("/ true", "/docs/ true");
        // 升级前保存的规则,这一列是默认值 false
        gateway.database.rulesOf(1).forEach(rule -> rule.stripPrefix = false);

        SiteResult updated = updateRules(1, staticFiles("/"), staticFiles("/docs/"), staticFiles("/new/"));

        assertThat(stripPrefixes(updated)).as("原有的规则不变,新增的规则去掉前缀")
                .containsExactly("/ false", "/docs/ false", "/new/ true");
        assertThat(gateway.configuredSite(1).getRules())
                .extracting(rule -> rule.getPath() + " " + rule.isStripPrefix())
                .containsExactly("/ false", "/docs/ false", "/new/ true");

        assertThat(stripPrefixes(updateRules(1, staticFiles("/docs").stripPrefix(true))))
                .as("明确指定时按指定的,即使只差末尾的 /").containsExactly("/docs true");
    }
}
