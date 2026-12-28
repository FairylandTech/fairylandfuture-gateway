package com.fairylandfuture.gateway.infrastructure.adapter.kong;

import com.fairylandfuture.gateway.common.exception.ProxyRejectedException;
import com.fairylandfuture.gateway.domain.model.proxy.valueobject.ProxyConfiguration;
import com.fairylandfuture.gateway.domain.model.site.valueobject.AdminHost;
import com.fairylandfuture.gateway.domain.model.upstream.UpstreamDomain;
import com.fairylandfuture.gateway.domain.model.upstream.valueobject.Target;
import com.fairylandfuture.gateway.domain.port.ProxyServer;
import com.fairylandfuture.gateway.infrastructure.InfrastructureTest;
import com.fairylandfuture.gateway.infrastructure.adapter.kong.FakeKong.Mode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Spring 创建的 ProxyServer:Kong 的地址和 kong.yml 的位置来自设置,客户端由 Spring Boot 的 RestClient.Builder 创建。
 * 只验证装配。各种情况下的行为在 KongProxyServerTest,那里不需要数据库。
 */
class KongProxyServerWiringTest extends InfrastructureTest {

    private static final FakeKong kong;
    private static final ProxyConfiguration CONFIGURATION = new ProxyConfiguration(
            List.of(UpstreamDomain.builder().id(1L).name("web").targets(List.of(new Target("web", 80))).build()),
            List.of(), Map.of(), List.of(), List.of(), new AdminHost(null, null));

    static {
        try {
            kong = new FakeKong();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Autowired
    private ProxyServer proxyServer;

    @DynamicPropertySource
    static void kongAddress(DynamicPropertyRegistry registry) {
        registry.add("gateway.kong-admin-url", kong::url);
    }

    @BeforeEach
    void resetKong() {
        kong.reset();
    }

    @Test
    void usesKongAddressAndConfigFileFromSettings() {
        proxyServer.apply(CONFIGURATION);

        assertThat(kong.config).isEqualTo(KongConfigs.render(CONFIGURATION)).contains("target: web:80");
        assertThat(kongYml()).hasContent(kong.config);
        assertThat(proxyServer.isInSync(CONFIGURATION)).isTrue();
    }

    @Test
    void clientBuiltBySpringReadsTheRejection() {
        kong.mode = Mode.REJECT;

        assertThatThrownBy(() -> proxyServer.apply(CONFIGURATION))
                .isInstanceOf(ProxyRejectedException.class).hasMessage("declarative config is invalid");
    }
}
