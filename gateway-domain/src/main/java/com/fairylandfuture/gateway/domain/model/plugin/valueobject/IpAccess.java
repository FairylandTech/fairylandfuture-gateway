package com.fairylandfuture.gateway.domain.model.plugin.valueobject;

import com.fairylandfuture.gateway.common.exception.DomainException;
import com.fairylandfuture.gateway.common.support.Cidr;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.util.List;

/**
 * IP 黑白名单,内容是 IP 或网段。
 * allow 不为空时只有名单里的 IP 可以访问。同时在两个名单里的 IP 不能访问。
 */
@Getter
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public final class IpAccess {

    /**
     * 不限制。
     */
    public static final IpAccess NONE = new IpAccess(List.of(), List.of());

    private final List<String> allow;
    private final List<String> deny;

    /**
     * 为 null 的名单视为空。
     */
    public static IpAccess parse(List<String> allow, List<String> deny) {
        return new IpAccess(parseAll(allow), parseAll(deny));
    }

    public static IpAccess restore(List<String> allow, List<String> deny) {
        return new IpAccess(allow, deny);
    }

    private static List<String> parseAll(List<String> inputs) {
        return inputs == null ? List.of() : inputs.stream().map(IpAccess::parse).distinct().toList();
    }

    private static String parse(String input) {
        String value = input == null ? "" : input.strip();
        if (!Cidr.isValid(value)) {
            throw DomainException.invalid("IP 或网段的格式不正确:" + input);
        }
        return value;
    }

    public boolean isUnrestricted() {
        return allow.isEmpty() && deny.isEmpty();
    }
}
