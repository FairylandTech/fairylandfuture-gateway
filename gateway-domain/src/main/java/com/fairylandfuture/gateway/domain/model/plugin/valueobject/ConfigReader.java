package com.fairylandfuture.gateway.domain.model.plugin.valueobject;

import com.fairylandfuture.gateway.common.enums.ErrorCode;
import com.fairylandfuture.gateway.common.exception.DomainException;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 读取插件配置的 JSON 对象。不认识的字段、显式的 null 和类型不对的值都拒绝,错误详情写明插件和字段,不回显填写的值。
 */
final class ConfigReader {

    private final String plugin;
    private final Map<String, ?> input;

    ConfigReader(String plugin, Map<String, ?> input, String... fields) {
        this.plugin = plugin;
        this.input = input == null ? Map.of() : input;
        Set<String> known = Set.of(fields);
        for (String field : this.input.keySet()) {
            if (!known.contains(field)) {
                throw invalid(field, "不是这个插件的字段");
            }
        }
    }

    DomainException invalid(String field, String reason) {
        return DomainException.invalid(ErrorCode.VALIDATION_FAILED, "插件 " + plugin + " 的 " + field + " " + reason,
                Map.of("plugin", plugin, "field", field));
    }

    boolean has(String field) {
        return input.containsKey(field);
    }

    private Object value(String field) {
        Object value = input.get(field);
        if (value == null && input.containsKey(field)) {
            throw invalid(field, "不能为 null,不需要时不要传这个字段");
        }
        return value;
    }

    Integer integer(String field, long min, long max) {
        Object value = value(field);
        if (value == null) {
            return null;
        }
        long number = switch (value) {
            case Integer i -> i;
            case Long l -> l;
            case Short s -> s;
            case BigInteger big when big.bitLength() < 63 -> big.longValue();
            case BigDecimal decimal when isIntegral(decimal) -> decimal.longValueExact();
            case Double d when d == Math.rint(d) && Math.abs(d) < 1e15 -> d.longValue();
            default -> throw invalid(field, "应为整数");
        };
        if (number < min || number > max) {
            throw invalid(field, "应为 " + min + " 到 " + max + " 的整数");
        }
        return (int) number;
    }

    private static boolean isIntegral(BigDecimal decimal) {
        return decimal.stripTrailingZeros().scale() <= 0 && decimal.abs().compareTo(BigDecimal.valueOf(1e15)) < 0;
    }

    Boolean bool(String field) {
        Object value = value(field);
        if (value != null && !(value instanceof Boolean)) {
            throw invalid(field, "应为 true 或 false");
        }
        return (Boolean) value;
    }

    String string(String field) {
        Object value = value(field);
        if (value != null && !(value instanceof String)) {
            throw invalid(field, "应为字符串");
        }
        return (String) value;
    }

    /**
     * 不包括 null 的项,最多 maxItems 项(去重之前)。
     */
    List<String> strings(String field, int maxItems) {
        Object value = value(field);
        if (value == null) {
            return null;
        }
        if (!(value instanceof List<?> items)) {
            throw invalid(field, "应为字符串数组");
        }
        if (items.size() > maxItems) {
            throw invalid(field, "最多 " + maxItems + " 项");
        }
        List<String> strings = new ArrayList<>();
        for (Object item : items) {
            if (!(item instanceof String string)) {
                throw invalid(field, "的每一项都应为字符串");
            }
            strings.add(string);
        }
        return List.copyOf(strings);
    }
}
