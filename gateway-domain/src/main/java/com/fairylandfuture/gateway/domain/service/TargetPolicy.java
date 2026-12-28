package com.fairylandfuture.gateway.domain.service;

import com.fairylandfuture.gateway.common.exception.DomainException;
import com.fairylandfuture.gateway.common.support.Cidr;
import com.fairylandfuture.gateway.domain.model.upstream.valueobject.Target;

import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 领域服务:拒绝把网关自身、本机回环和云主机元数据等地址登记为后端。
 */
public class TargetPolicy {

    /**
     * 最后一段是数字的主机名会被某些解析器当作 IP(如 127.1、0x7f000001),只接受标准写法。
     */
    private static final Pattern NUMERIC_TAIL = Pattern.compile("(?:.*\\.)?(?:\\d+|0x[0-9a-f]*)");
    private static final Cidr LINK_LOCAL = Cidr.parse("169.254.0.0/16");

    private final Set<String> reservedHosts;
    private final Cidr controlSubnet;

    public TargetPolicy(Set<String> reservedHosts, String controlSubnet) {
        this.reservedHosts = reservedHosts;
        this.controlSubnet = Cidr.parse(controlSubnet);
    }

    /**
     * 解析并检查一组地址,不允许重复。
     */
    public List<Target> parseAll(List<String> values) {
        List<Target> targets = values.stream().map(Target::parse).toList();
        targets.forEach(this::check);
        if (targets.stream().distinct().count() != targets.size()) {
            throw DomainException.invalid("后端地址重复");
        }
        return targets;
    }

    private void check(Target target) {
        String host = target.getHost();
        if (host.equals("localhost") || host.endsWith(".localhost") || reservedHosts.contains(host)) {
            throw DomainException.invalid("不能使用网关内部的地址:" + target);
        }
        if (Cidr.isIpv4(host)) {
            int ip = Cidr.toInt(host);
            int first = ip >>> 24;
            if (first == 0 || first == 127 || first >= 224 || LINK_LOCAL.contains(ip) || controlSubnet.contains(ip)) {
                throw DomainException.invalid("不能使用该 IP 作为后端:" + target);
            }
        } else if (NUMERIC_TAIL.matcher(host).matches()) {
            throw DomainException.invalid("IP 地址格式不正确:" + target);
        }
    }
}
