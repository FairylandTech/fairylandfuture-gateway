package com.fairylandfuture.gateway.common.support;

import lombok.AccessLevel;
import lombok.AllArgsConstructor;

import java.net.InetAddress;
import java.util.regex.Pattern;

/**
 * IPv4 网段。
 */
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public final class Cidr {

    private static final Pattern IPV4 = Pattern.compile("(?:(?:25[0-5]|2[0-4]\\d|1?\\d?\\d)(?:\\.(?!$)|$)){4}");

    private final int network;
    private final int mask;

    public static Cidr parse(String value) {
        String[] parts = value.split("/");
        int bits = parts.length == 2 ? Integer.parseInt(parts[1]) : -1;
        if (bits < 1 || bits > 32 || !isIpv4(parts[0])) {
            throw new IllegalArgumentException("网段格式不正确:" + value);
        }
        int mask = -1 << (32 - bits);
        return new Cidr(toInt(parts[0]) & mask, mask);
    }

    /**
     * 是否为 IPv4 或 IPv6 的地址或网段。
     */
    public static boolean isValid(String value) {
        String[] parts = value.split("/", -1);
        boolean v6 = parts[0].contains(":");
        if (parts.length > 2 || !v6 && !isIpv4(parts[0])) {
            return false;
        }
        try {
            InetAddress.ofLiteral(parts[0]); // 只解析 IP 文本,不查询 DNS
            int prefix = parts.length == 2 ? Integer.parseInt(parts[1]) : 0;
            return prefix >= 0 && prefix <= (v6 ? 128 : 32);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /**
     * 是否为标准写法的 IPv4 地址。
     */
    public static boolean isIpv4(String value) {
        return IPV4.matcher(value).matches();
    }

    public static int toInt(String ip) {
        int result = 0;
        for (String part : ip.split("\\.")) {
            result = result << 8 | Integer.parseInt(part);
        }
        return result;
    }

    public boolean contains(int ip) {
        return (ip & mask) == network;
    }
}
