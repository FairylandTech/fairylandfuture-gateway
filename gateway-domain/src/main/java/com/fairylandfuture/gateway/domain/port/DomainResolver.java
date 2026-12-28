package com.fairylandfuture.gateway.domain.port;

import java.net.InetAddress;
import java.util.List;

/**
 * 查询域名的 DNS 解析结果。
 */
public interface DomainResolver {

    /**
     * 域名的全部 IPv4 和 IPv6 地址。没有解析记录或查询失败时为空。
     */
    List<InetAddress> resolve(String domain);
}
