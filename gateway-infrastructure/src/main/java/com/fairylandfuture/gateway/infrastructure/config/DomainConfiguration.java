package com.fairylandfuture.gateway.infrastructure.config;

import com.fairylandfuture.gateway.domain.model.site.valueobject.AdminHost;
import com.fairylandfuture.gateway.domain.model.user.valueobject.BuiltInKey;
import com.fairylandfuture.gateway.domain.service.CertificateRetention;
import com.fairylandfuture.gateway.domain.service.DnsPolicy;
import com.fairylandfuture.gateway.domain.service.DomainQuota;
import com.fairylandfuture.gateway.domain.service.PluginChangePolicy;
import com.fairylandfuture.gateway.domain.service.PluginResolver;
import com.fairylandfuture.gateway.domain.service.RetentionPolicy;
import com.fairylandfuture.gateway.domain.service.TargetPolicy;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 领域层不依赖 Spring,由这里创建需要配置的对象。
 */
@Configuration
@RequiredArgsConstructor
class DomainConfiguration {

    private final GatewayProperties properties;

    @Bean
    TargetPolicy targetPolicy() {
        return new TargetPolicy(properties.getReservedHosts(), properties.getControlSubnet());
    }

    @Bean
    AdminHost adminDomain() {
        return new AdminHost(properties.getAdminDomain(), properties.getAdminAllow(), properties.getWebUrl());
    }

    @Bean
    BuiltInKey builtInKey() {
        return new BuiltInKey(properties.getAdminKey());
    }

    @Bean
    DomainQuota domainQuota() {
        return new DomainQuota(properties.getMaxDomains());
    }

    @Bean
    DnsPolicy dnsPolicy() {
        return new DnsPolicy(properties.getPublicIps());
    }

    @Bean
    CertificateRetention certificateRetention() {
        return new CertificateRetention(properties.getAcme().getRetainRemoved());
    }

    @Bean
    PluginResolver pluginResolver() {
        return new PluginResolver();
    }

    @Bean
    PluginChangePolicy pluginChangePolicy() {
        return new PluginChangePolicy();
    }

    @Bean
    RetentionPolicy retentionPolicy() {
        return new RetentionPolicy(properties.getRelease().getKeep());
    }
}
