package com.fairylandfuture.gateway.application.service;

import com.fairylandfuture.gateway.application.contract.result.system.SystemStatus;
import com.fairylandfuture.gateway.application.testkit.FakeProxyServer.Mode;
import com.fairylandfuture.gateway.application.testkit.GatewayFixture;
import com.fairylandfuture.gateway.common.enums.CertificateState;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 系统状态:Kong 是否可用、是否与数据一致,证书签发是否启用,以及管理域名。
 */
class SystemServiceTest {

    private final GatewayFixture gateway = new GatewayFixture();

    private SystemStatus status() {
        return gateway.systemService.status();
    }

    /**
     * 全新安装时 Kong 里没有配置,数据也是空的,这也是一致。
     */
    @Test
    void emptyGatewayIsInSync() {
        SystemStatus status = status();

        assertThat(status.getProxy().isReachable()).isTrue();
        assertThat(status.getProxy().isInSync()).isTrue();
        assertThat(status.getAdminDomain()).as("没有设置管理域名").isNull();
        gateway.reconcile();
        assertThat(gateway.proxy.loads()).as("Kong 也没有任何配置,不用下发").isZero();
        assertThat(gateway.proxy.fileMatchesLoaded()).as("但 kong.yml 要有").isTrue();
    }

    @Test
    void reportsKongThatIsDownOrOutdated() {
        gateway.createUpstream("a", "a:80");
        assertThat(status().getProxy().isInSync()).isTrue();

        gateway.proxy.replaceLoaded(null);
        assertThat(status().getProxy().isReachable()).isTrue();
        assertThat(status().getProxy().isInSync()).isFalse();

        gateway.proxy.mode = Mode.UNAVAILABLE;
        assertThat(status().getProxy().isReachable()).as("Kong 不可用时仍然返回状态").isFalse();
        assertThat(status().getProxy().isInSync()).isFalse();
        assertThat(status().isAcmeEnabled()).isTrue();
    }

    @Test
    void reportsTheCertificateAuthority() {
        assertThat(status().isAcmeEnabled()).isTrue();
        assertThat(status().getAcmeDirectory()).isEqualTo(gateway.authority.directory);

        gateway.authority.termsAgreed = false;
        assertThat(status().isAcmeEnabled()).as("没有同意服务条款").isFalse();
    }

    @Test
    void reportsTheAdminDomainWithItsCertificate() {
        GatewayFixture configured = gateway.restart(settings -> settings.adminDomain("admin.example.com"));
        assertThat(configured.systemService.status().getAdminDomain().getCertificate()).isNull();
        gateway.authority.unreachable.add("admin.example.com");

        configured.certificateIssuer.runOnce();

        assertThat(configured.systemService.status().getAdminDomain()).satisfies(admin -> {
            assertThat(admin.getDomain()).isEqualTo("admin.example.com");
            assertThat(admin.getAllow()).as("空的表示不限制").isEmpty();
            assertThat(admin.getCertificate().getState()).isEqualTo(CertificateState.FAILED);
            assertThat(admin.getCertificate().getLastError()).contains("Connection refused");
        });
    }

    @Test
    void readingTheStatusChangesNothing() {
        gateway.createUpstream("a", "a:80");
        int requests = gateway.proxy.requests.get();
        int transactions = gateway.transaction.begun();

        status();

        assertThat(gateway.proxy.requests).hasValue(requests);
        assertThat(gateway.transaction.begun()).as("不排队,Kong 响应慢时也能查看").isEqualTo(transactions);
    }
}
