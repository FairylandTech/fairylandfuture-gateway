package com.fairylandfuture.gateway.domain.model.plugin.valueobject;

import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 请求体的大小上限,超过时网关返回 413。只作用于业务站点,不影响管理 API 上传 zip。
 */
@Getter
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public final class RequestSizeConfig implements PluginConfig {

    public static final String NAME = "request-size-limiting";
    public static final List<String> UNITS = List.of("megabytes", "kilobytes", "bytes");
    public static final String DEFAULT_UNIT = "megabytes";
    /**
     * 上限最大 1 GB。需要更大时不要启用这个插件。
     */
    public static final long MAX_BYTES = 1024L * 1024 * 1024;

    private final int allowedPayloadSize;
    /**
     * 为 null 时是 megabytes。
     */
    private final String sizeUnit;

    public static RequestSizeConfig parse(Map<String, ?> input) {
        ConfigReader reader = new ConfigReader(NAME, input, "allowedPayloadSize", "sizeUnit");
        Integer size = reader.integer("allowedPayloadSize", 1, MAX_BYTES);
        if (size == null) {
            throw reader.invalid("allowedPayloadSize", "必须填写");
        }
        String unit = reader.string("sizeUnit");
        if (unit != null && !UNITS.contains(unit)) {
            throw reader.invalid("sizeUnit", "只能是 " + String.join("、", UNITS));
        }
        RequestSizeConfig config = new RequestSizeConfig(size, unit);
        if (config.bytes() > MAX_BYTES) {
            throw reader.invalid("allowedPayloadSize", "最大 1024 megabytes");
        }
        return config;
    }

    public String unit() {
        return sizeUnit == null ? DEFAULT_UNIT : sizeUnit;
    }

    public long bytes() {
        return allowedPayloadSize * switch (unit()) {
            case "kilobytes" -> 1024L;
            case "bytes" -> 1L;
            default -> 1024L * 1024;
        };
    }

    @Override
    public Map<String, Object> toMap() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("allowedPayloadSize", allowedPayloadSize);
        if (sizeUnit != null) {
            map.put("sizeUnit", sizeUnit);
        }
        return map;
    }
}
