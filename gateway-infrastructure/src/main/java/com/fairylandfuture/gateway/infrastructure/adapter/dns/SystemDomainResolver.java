package com.fairylandfuture.gateway.infrastructure.adapter.dns;

import com.fairylandfuture.gateway.domain.port.DomainResolver;
import org.springframework.stereotype.Component;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.List;

/**
 * 使用系统的 DNS 设置。Java 会把结果缓存 30 秒。
 */
@Component
class SystemDomainResolver implements DomainResolver {

    @Override
    public List<InetAddress> resolve(String domain) {
        try {
            return List.of(InetAddress.getAllByName(domain));
        } catch (UnknownHostException e) {
            return List.of();
        }
    }
}
