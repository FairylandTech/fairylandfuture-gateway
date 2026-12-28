package com.fairylandfuture.gateway.domain.service;

import com.fairylandfuture.gateway.common.support.Cidr;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * 申请证书之前,判断域名是否已经解析到本网关。没有设置公网 IP 时不检查。
 */
public class DnsPolicy {

    private final List<InetAddress> expected;

    public DnsPolicy(List<String> publicIps) {
        expected = publicIps == null ? List.of() : publicIps.stream().map(String::strip)
                .filter(value -> !value.isEmpty()).map(DnsPolicy::parse).toList();
    }

    private static InetAddress parse(String value) {
        if (value.contains("/") || !Cidr.isValid(value)) {
            throw new IllegalArgumentException("GATEWAY_PUBLIC_IPS 的格式不正确,应为 IP:" + value);
        }
        return InetAddress.ofLiteral(value);
    }

    private static String format(Collection<InetAddress> addresses) {
        return addresses.stream().map(InetAddress::getHostAddress).sorted().collect(Collectors.joining("、"));
    }

    public boolean isEnabled() {
        return !expected.isEmpty();
    }

    /**
     * 返回还不能申请证书的原因,可以申请时为空。
     * 证书机构可能访问解析结果里的任意一个地址,所以只有一部分正确也不行。
     * 只设置了 IPv4 时不检查 IPv6 的解析结果,反过来也一样,因为不知道它们是否属于本网关。
     */
    public Optional<String> findProblem(Collection<InetAddress> resolved) {
        if (resolved.isEmpty()) {
            return Optional.of("域名没有解析记录,应解析到 " + format(expected));
        }
        boolean wrong = resolved.stream().anyMatch(address -> !expected.contains(address)
                && expected.stream().anyMatch(ip -> ip instanceof Inet4Address == address instanceof Inet4Address));
        if (wrong || resolved.stream().noneMatch(expected::contains)) {
            return Optional.of("域名解析到 " + format(resolved) + ",应解析到 " + format(expected));
        }
        return Optional.empty();
    }
}
