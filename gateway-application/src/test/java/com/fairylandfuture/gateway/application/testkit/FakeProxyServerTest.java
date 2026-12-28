package com.fairylandfuture.gateway.application.testkit;

import com.fairylandfuture.gateway.application.contract.result.system.ProxyStatus;
import com.fairylandfuture.gateway.application.testkit.FakeProxyServer.Mode;
import com.fairylandfuture.gateway.common.enums.ErrorCode;
import com.fairylandfuture.gateway.common.exception.DomainException.Type;
import com.fairylandfuture.gateway.common.exception.ProxyFileException;
import com.fairylandfuture.gateway.common.exception.ProxyRejectedException;
import com.fairylandfuture.gateway.common.exception.ProxyUnavailableException;
import org.junit.jupiter.api.Test;

import static com.fairylandfuture.gateway.application.testkit.Commands.proxy;
import static com.fairylandfuture.gateway.application.testkit.Commands.site;
import static com.fairylandfuture.gateway.application.testkit.DomainAssertions.assertRejected;
import static com.fairylandfuture.gateway.application.testkit.FakeProxyServer.hasSiteDomain;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 代替 Kong 的替身在各种情况下的表现,要与 KongProxyServer 一致。
 */
class FakeProxyServerTest {

    private final GatewayFixture gateway = new GatewayFixture();
    private final FakeProxyServer proxy = gateway.proxy;

    private static void assertStatus(ProxyStatus status, boolean reachable, boolean inSync) {
        assertThat(status.isReachable()).as("reachable").isEqualTo(reachable);
        assertThat(status.isInSync()).as("inSync").isEqualTo(inSync);
    }

    @Test
    void emptyGatewayIsInSyncWithEmptyKong() {
        assertStatus(gateway.publisher.status(), true, true);

        gateway.reconcile();

        assertThat(proxy.loads()).as("不用下发").isZero();
        assertThat(proxy.fileMatchesLoaded()).as("kong.yml 不存在时写入").isTrue();
    }

    @Test
    void adminDomainAloneIsAConfiguration() {
        GatewayFixture withAdminDomain = new GatewayFixture(settings -> settings.adminDomain("admin.example.com"));

        assertStatus(withAdminDomain.publisher.status(), true, false);
        withAdminDomain.reconcile();

        assertThat(withAdminDomain.proxy.loads()).isEqualTo(1);
        assertThat(withAdminDomain.proxy.loadedText()).contains("admin admin.example.com");
    }

    @Test
    void rejectedConfigurationIsNotLoaded() {
        gateway.createUpstream("web", "web:80");
        String before = proxy.loadedText();
        proxy.mode = Mode.REJECT;

        assertThatThrownBy(() -> gateway.createUpstream("api", "api:80")).isInstanceOf(ProxyRejectedException.class)
                .hasMessage(FakeProxyServer.REJECTION);

        assertThat(proxy.loadedText()).isEqualTo(before);
        assertThat(proxy.loads()).isEqualTo(1);
        assertThat(proxy.received()).as("被拒绝的也记录").hasSize(2);
        assertThat(gateway.upstreams.findAll()).hasSize(1);
    }

    @Test
    void rejectIfOnlyRejectsMatchingConfigurations() {
        gateway.createUpstream("web", "web:80");
        proxy.rejectIf = hasSiteDomain("b.example.com");

        gateway.createSite("a.example.com", "/", "web");
        assertThatThrownBy(() -> gateway.createSite("b.example.com", "/", "web"))
                .isInstanceOf(ProxyRejectedException.class);

        assertThat(gateway.configuration().getSites()).hasSize(1);
    }

    @Test
    void unavailableKongCannotBeQueried() {
        proxy.mode = Mode.UNAVAILABLE;

        assertThatThrownBy(() -> gateway.createUpstream("web", "web:80")).isInstanceOf(ProxyUnavailableException.class);

        assertStatus(gateway.publisher.status(), false, false);
        assertThat(proxy.loads()).isZero();
        gateway.reconcile();
        assertThat(proxy.loads()).as("自动修复时连不上只记日志").isZero();
    }

    @Test
    void errorAfterLoadingLeavesKongAheadOfTheData() {
        proxy.mode = Mode.ERROR_AFTER_LOADING;

        assertThatThrownBy(() -> gateway.createUpstream("web", "web:80")).isInstanceOf(ProxyUnavailableException.class);

        assertThat(gateway.upstreams.findAll()).as("数据已经回滚").isEmpty();
        assertThat(proxy.loadedText()).as("Kong 却已经加载").contains("upstream 1");
        proxy.mode = Mode.ACCEPT;
        assertStatus(gateway.publisher.status(), true, false);
        gateway.reconcile();
        assertThat(proxy.loadedText()).isEmpty();
        assertThat(proxy.loads()).isEqualTo(2);
    }

    @Test
    void fileErrorKeepsKongLoadedAndIsRepairedLater() {
        proxy.mode = Mode.FILE_ERROR;

        assertThatThrownBy(() -> gateway.createUpstream("web", "web:80")).isInstanceOf(ProxyFileException.class);

        assertThat(proxy.loads()).isEqualTo(1);
        assertThat(proxy.fileMatchesLoaded()).isFalse();
        proxy.mode = Mode.ACCEPT;
        gateway.reconcile();
        assertThat(proxy.loads()).as("Kong 里是回滚前的配置,重新下发").isEqualTo(2);
        assertThat(proxy.fileMatchesLoaded()).isTrue();
    }

    @Test
    void tooLargeConfigurationsAreNotSent() {
        proxy.tooLargeIf = configuration -> configuration.getUpstreams().size() > 1;
        gateway.createUpstream("web", "web:80");

        assertRejected(() -> gateway.createUpstream("api", "api:80"), Type.INVALID, ErrorCode.VALIDATION_FAILED);

        assertThat(proxy.received()).hasSize(1);
        assertThat(gateway.upstreams.findAll()).hasSize(1);
    }

    @Test
    void comparesOnlyWhatKongSees() {
        gateway.createUpstream("web", "web:80");
        gateway.createSite("a.example.com", "/", "web");
        String before = proxy.loadedText();

        gateway.siteService.update(gateway.admin, 1, site("a.example.com", proxy("/", "web")).name("改名").build());
        assertThat(proxy.loadedText()).as("站点的名称不会写进 kong.yml").isEqualTo(before);

        gateway.siteService.update(gateway.admin, 1, site("a.example.com", proxy("/v2/", "web")).build());
        assertThat(proxy.loadedText()).isNotEqualTo(before);
        assertThat(proxy.loads()).as("每次修改都下发,不管内容变了没有").isEqualTo(4);
    }

    @Test
    void replacedConfigurationIsRestoredByReconcile() {
        gateway.createUpstream("web", "web:80");
        String expected = proxy.loadedText();
        proxy.replaceLoaded(null);
        proxy.deleteFile();

        gateway.reconcile();

        assertThat(proxy.loadedText()).isEqualTo(expected);
        assertThat(proxy.fileMatchesLoaded()).isTrue();
    }
}
