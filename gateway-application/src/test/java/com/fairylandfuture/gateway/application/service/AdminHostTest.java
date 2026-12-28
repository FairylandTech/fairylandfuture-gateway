package com.fairylandfuture.gateway.application.service;

import com.fairylandfuture.gateway.application.contract.result.site.DomainBindResult;
import com.fairylandfuture.gateway.application.contract.result.system.SystemStatus.AdminDomainStatus;
import com.fairylandfuture.gateway.application.testkit.GatewayFixture;
import com.fairylandfuture.gateway.common.enums.CertificateState;
import com.fairylandfuture.gateway.common.enums.DomainBindStatus;
import com.fairylandfuture.gateway.common.enums.ErrorCode;
import com.fairylandfuture.gateway.common.exception.DomainException.Type;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.IssuedCertificate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static com.fairylandfuture.gateway.application.testkit.Commands.proxy;
import static com.fairylandfuture.gateway.application.testkit.Commands.site;
import static com.fairylandfuture.gateway.application.testkit.DomainAssertions.assertRejected;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

/**
 * 管理域名:启动时的检查、它的证书,以及站点不能使用它。证书的状态和重试见 CertificateServiceTest。
 * 有了证书才开放管理 API,由 gateway-infrastructure 的 KongConfigRenderer 决定,这里只看交给它的内容。
 */
class AdminHostTest {

    private static final String DOMAIN = "admin.example.com";

    private final GatewayFixture gateway = new GatewayFixture(
            settings -> settings.adminDomain("Admin.Example.com", "203.0.113.0/24", "198.51.100.7"));

    @BeforeEach
    void createBackend() {
        gateway.createUpstream("a", "a:80");
    }

    private List<String> certificates() {
        return gateway.database.certificates.rows().stream().map(row -> row.domain).toList();
    }

    private List<String> deliveredCertificates() {
        return gateway.configuration().getCertificates().stream().map(IssuedCertificate::getDomain).toList();
    }

    private AdminDomainStatus status() {
        return gateway.systemService.status().getAdminDomain();
    }

    // ---------- 证书 ----------

    @Test
    void certificateIsIssuedWithoutAnySite() {
        gateway.reconcile();
        assertThat(gateway.configuration().getAdminDomain().getName()).get().hasToString(DOMAIN);
        assertThat(gateway.configuration().getAdminDomain().getAllow())
                .containsExactly("203.0.113.0/24", "198.51.100.7");
        assertThat(deliveredCertificates()).isEmpty();
        assertThat(status().getDomain()).isEqualTo(DOMAIN);
        assertThat(status().getAllow()).containsExactly("203.0.113.0/24", "198.51.100.7");
        assertThat(status().getCertificate()).as("还没有开始申请").isNull();

        gateway.certificateIssuer.runOnce();

        assertThat(gateway.authority.issued()).containsExactly(DOMAIN);
        assertThat(deliveredCertificates()).containsExactly(DOMAIN);
        assertThat(status().getCertificate().getDomain()).isEqualTo(DOMAIN);
        assertThat(status().getCertificate().getState()).isEqualTo(CertificateState.ACTIVE);
        assertThat(gateway.systemService.status().getProxy().isInSync()).isTrue();
    }

    @Test
    void deletingSitesKeepsAdminCertificate() {
        gateway.createSite("a.example.com", "/", "a");
        gateway.certificateIssuer.runOnce();
        assertThat(certificates()).containsExactlyInAnyOrder("a.example.com", DOMAIN);

        gateway.siteService.delete(1);

        assertThat(certificates()).containsExactly(DOMAIN);
        assertThat(deliveredCertificates()).containsExactly(DOMAIN);
    }

    // ---------- 站点不能使用 ----------

    @Test
    void sitesCannotUseAdminDomain() {
        gateway.createSite("a.example.com", "/", "a");
        int requests = gateway.proxy.requests.get();

        assertRejected(() -> gateway.createSite("ADMIN.example.com", "/", "a"),
                Type.CONFLICT, ErrorCode.DOMAIN_CONFLICT).withMessage("该域名保留给管理 API")
                .satisfies(e -> assertThat(e.getDetails()).isEqualTo(Map.of("domains", List.of(DOMAIN))));
        assertRejected(() -> gateway.siteService.update(gateway.admin, 1,
                        site("a.example.com", proxy("/", "a")).domains(List.of("a.example.com", DOMAIN)).build()),
                Type.CONFLICT, ErrorCode.DOMAIN_CONFLICT).withMessage("该域名保留给管理 API");
        assertThat(gateway.proxy.requests).hasValue(requests);

        assertThat(gateway.siteHostService.add(1, List.of(DOMAIN, "b.example.com"))).as("批量添加时不影响其他域名")
                .extracting(DomainBindResult::getDomain, DomainBindResult::getStatus, DomainBindResult::getMessage)
                .containsExactly(tuple(DOMAIN, DomainBindStatus.CONFLICT, "该域名保留给管理 API"),
                        tuple("b.example.com", DomainBindStatus.ADDED, null));
        assertThat(gateway.siteService.get(1).getDomains()).containsExactly("a.example.com", "b.example.com");
    }

    // ---------- 启动 ----------

    /**
     * 站点先绑定了域名,之后才在 .env 里把它设为管理域名。继续启动的话,两边的路由会冲突。
     */
    @Test
    void refusesToStartWhenSiteUsesTheDomain() {
        gateway.createSite("a.example.com", "/", "a");
        gateway.certificateIssuer.runOnce();
        GatewayFixture restarted = gateway.restart(settings -> settings.adminDomain("A.example.com"));

        assertThatThrownBy(() -> restarted.adminHostInitializer.run(null)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("GATEWAY_ADMIN_DOMAIN").hasMessageContaining("测试站点")
                .hasMessageContaining("a.example.com");

        assertThat(certificates()).as("启动失败时什么都不清理,改回设置后可以继续使用")
                .containsExactlyInAnyOrder("a.example.com", DOMAIN);
    }

    @Test
    void removesCertificateOfPreviousAdminDomain() {
        gateway.createSite("a.example.com", "/", "a");
        gateway.certificateIssuer.runOnce();
        gateway.adminHostInitializer.run(null);
        assertThat(certificates()).as("设置没有变时保留").containsExactlyInAnyOrder("a.example.com", DOMAIN);

        GatewayFixture renamed = gateway.restart(settings -> settings.adminDomain("new-admin.example.com"));
        renamed.adminHostInitializer.run(null);
        assertThat(certificates()).as("站点的证书不受影响").containsExactly("a.example.com");

        renamed.certificateIssuer.runOnce();
        assertThat(certificates()).containsExactlyInAnyOrder("a.example.com", "new-admin.example.com");
        assertThat(renamed.createSite(DOMAIN, "/", "a").getDomains()).as("以前的管理域名可以给站点使用")
                .containsExactly(DOMAIN);
    }

    @Test
    void removesCertificateWhenAdminDomainIsCancelled() {
        gateway.certificateIssuer.runOnce();
        GatewayFixture cancelled = gateway.restart(settings -> settings.adminDomain(null));

        cancelled.adminHostInitializer.run(null);
        cancelled.reconcile();
        cancelled.certificateIssuer.runOnce();

        assertThat(certificates()).isEmpty();
        assertThat(deliveredCertificates()).isEmpty();
        assertThat(gateway.authority.issued()).as("不再申请").hasSize(1);
    }

    @Test
    void logsHowTheAdminDomainIsServed() {
        assertThat(startupLogs(gateway)).containsExactly("管理域名:admin.example.com,允许访问的 IP:"
                + "[203.0.113.0/24, 198.51.100.7],没有设置管理前端(GATEWAY_WEB_URL),只开放 API 和 API 文档");
        assertThat(startupLogs(gateway.restart(settings -> settings.adminDomain(DOMAIN)
                .webUrl("http://admin-web:8080/")))).containsExactly(
                "管理域名:admin.example.com,允许访问的 IP:不限制,页面由 http://admin-web:8080 提供");
        assertThat(startupLogs(gateway.restart(settings -> settings.adminDomain(null)))).isEmpty();
    }

    private static List<String> startupLogs(GatewayFixture gateway) {
        try (SiteServiceLogs logs = SiteServiceLogs.capture()) {
            gateway.adminHostInitializer.run(null);
            return logs.messages();
        }
    }

    /**
     * 管理前端的地址是配置的一部分,要交给 Kong,也不能让自动修复每次都认为配置变了。
     */
    @Test
    void isInSyncAfterLoadingOnce() {
        GatewayFixture withPages = gateway.restart(settings -> settings.webUrl("http://admin-web:8080/"));
        assertThat(withPages.systemService.status().getProxy().isInSync()).as("改了设置").isFalse();

        withPages.reconcile();
        withPages.certificateIssuer.runOnce();
        assertThat(withPages.configuration().getAdminDomain().getWebUrl()).contains("http://admin-web:8080");
        assertThat(withPages.systemService.status().getProxy().isInSync()).isTrue();

        int loads = gateway.proxy.loads();
        withPages.reconcile();
        withPages.reconcile();
        assertThat(gateway.proxy.loads()).as("不重复下发").isEqualTo(loads);
    }
}
