package com.fairylandfuture.gateway.domain.model.plugin.valueobject;

import com.fairylandfuture.gateway.domain.model.site.valueobject.IpAccess;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * IP 黑白名单,内容是 IP 或网段。两个名单分别继承,见 PluginResolver。
 */
@Getter
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public final class IpRestrictionConfig implements PluginConfig {

    public static final String NAME = "ip-restriction";
    /**
     * 每一层每个名单最多的项数,在去重之前计算。
     */
    public static final int MAX_ITEMS = 200;

    /**
     * 为 null 表示本层没有填写,沿用上级的白名单;为空表示清除上级的白名单。
     */
    private final List<String> allow;
    /**
     * 为 null 和为空都表示本层不追加地址。
     */
    private final List<String> deny;

    public static IpRestrictionConfig parse(Map<String, ?> input) {
        ConfigReader reader = new ConfigReader(NAME, input, "allow", "deny");
        List<String> allow = cidrs(reader, "allow");
        List<String> deny = cidrs(reader, "deny");
        if (allow == null && deny == null) {
            throw reader.invalid("allow", "和 deny 至少填写一个");
        }
        return new IpRestrictionConfig(allow, deny);
    }

    private static List<String> cidrs(ConfigReader reader, String field) {
        List<String> values = reader.strings(field, MAX_ITEMS);
        return values == null ? null : IpAccess.parse(values, null).getAllow();
    }

    /**
     * 旧接口的 ipAllow 和 ipDeny,为空的名单不写。两个都为空时返回 null,表示本层没有覆盖。
     */
    public static IpRestrictionConfig legacy(List<String> ipAllow, List<String> ipDeny) {
        IpAccess access = IpAccess.parse(ipAllow, ipDeny);
        if (access.isUnrestricted()) {
            return null;
        }
        return new IpRestrictionConfig(access.getAllow().isEmpty() ? null : access.getAllow(),
                access.getDeny().isEmpty() ? null : access.getDeny());
    }

    /**
     * 继承计算后的最终名单,两个名单都有值。
     */
    public static IpRestrictionConfig merged(List<String> allow, List<String> deny) {
        return new IpRestrictionConfig(List.copyOf(allow), List.copyOf(deny));
    }

    public boolean hasAllow() {
        return allow != null;
    }

    public List<String> denyOrEmpty() {
        return deny == null ? List.of() : deny;
    }

    public List<String> allowOrEmpty() {
        return allow == null ? List.of() : allow;
    }

    @Override
    public Map<String, Object> toMap() {
        Map<String, Object> map = new LinkedHashMap<>();
        if (allow != null) {
            map.put("allow", allow);
        }
        if (deny != null) {
            map.put("deny", deny);
        }
        return map;
    }
}
