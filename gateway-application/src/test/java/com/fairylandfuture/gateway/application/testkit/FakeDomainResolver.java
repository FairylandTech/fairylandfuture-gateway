package com.fairylandfuture.gateway.application.testkit;

import com.fairylandfuture.gateway.domain.port.DomainResolver;

import java.net.InetAddress;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Stream;

/**
 * 代替 DNS 查询。没有设置过的域名没有解析记录。
 */
public final class FakeDomainResolver implements DomainResolver {

    private final Map<String, List<InetAddress>> records = new ConcurrentHashMap<>();
    private final List<String> queries = new CopyOnWriteArrayList<>();

    /**
     * 设置域名的解析结果,IPv4 和 IPv6 都可以。不传地址表示没有解析记录。
     */
    public void resolvesTo(String domain, String... addresses) {
        records.put(domain, Stream.of(addresses).map(InetAddress::ofLiteral).toList());
    }

    @Override
    public List<InetAddress> resolve(String domain) {
        queries.add(domain);
        return records.getOrDefault(domain, List.of());
    }

    /**
     * 查询过的域名。同一轮里的域名是同时查询的,顺序不固定。
     */
    public List<String> queries() {
        return List.copyOf(queries);
    }
}
