package com.fairylandfuture.gateway.application.service;

import com.fairylandfuture.gateway.domain.repository.PluginRepository;

/**
 * 本包里只在包内可见的部分,供 testkit 的 GatewayFixture 装配服务和模拟启动。
 * 测试不需要它:测试与这些类在同一个包里,可以直接使用。
 */
public final class ServiceInternals {

    private ServiceInternals() {
    }

    public static PluginSettings pluginSettings(PluginRepository plugins) {
        return new PluginSettings(plugins);
    }

    /**
     * CertificateIssuer 的 @PostConstruct。
     */
    public static void logStatus(CertificateIssuer issuer) {
        issuer.logStatus();
    }
}
