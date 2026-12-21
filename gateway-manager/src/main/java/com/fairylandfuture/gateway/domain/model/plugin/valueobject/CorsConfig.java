package com.fairylandfuture.gateway.domain.model.plugin.valueobject;

import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 跨域访问(CORS)。预检请求由网关直接应答,不转给后端,也不检查访问密钥。
 */
@Getter
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public final class CorsConfig implements PluginConfig {

    public static final String NAME = "cors";
    public static final List<String> METHODS =
            List.of("GET", "HEAD", "PUT", "PATCH", "POST", "DELETE", "OPTIONS", "TRACE", "CONNECT");
    public static final int MAX_ITEMS = 50;
    public static final int MAX_AGE = 86400;
    public static final String ANY_ORIGIN = "*";

    /**
     * 只接受完整的来源。Kong 把含有其他字符的值当作正则,不开放。
     */
    private static final Pattern ORIGIN = Pattern.compile(
            "(https?)://([a-z0-9](?:[a-z0-9-]*[a-z0-9])?(?:\\.[a-z0-9](?:[a-z0-9-]*[a-z0-9])?)*)(?::([0-9]{1,5}))?");
    private static final Pattern HEADER = Pattern.compile("[A-Za-z0-9!#$%&'*+.^_`|~-]{1,100}");

    /**
     * 允许的来源,如 https://app.example.com,不带默认端口,或者只有一项 *。
     */
    private final List<String> origins;
    /**
     * 为 null 时允许全部方法。
     */
    private final List<String> methods;
    /**
     * 允许的请求头,为 null 时允许预检请求里列出的全部请求头。
     */
    private final List<String> headers;
    /**
     * 允许网页读取的响应头,为 null 时只有默认的几个。
     */
    private final List<String> exposedHeaders;
    /**
     * 是否允许带上 cookie 等凭据,为 null 时不允许。
     */
    private final Boolean credentials;
    /**
     * 浏览器缓存预检结果的秒数,为 null 时不设置。
     */
    private final Integer maxAge;

    public static CorsConfig parse(Map<String, ?> input) {
        ConfigReader reader = new ConfigReader(NAME, input,
                "origins", "methods", "headers", "exposedHeaders", "credentials", "maxAge");
        List<String> origins = origins(reader);
        List<String> methods = methods(reader);
        List<String> headers = headers(reader, "headers");
        List<String> exposedHeaders = headers(reader, "exposedHeaders");
        Boolean credentials = reader.bool("credentials");
        if (Boolean.TRUE.equals(credentials) && origins.contains(ANY_ORIGIN)) {
            throw reader.invalid("credentials", "为 true 时 origins 不能是 *,浏览器会拒绝");
        }
        return new CorsConfig(origins, methods, headers, exposedHeaders, credentials,
                reader.integer("maxAge", 0, MAX_AGE));
    }

    private static List<String> origins(ConfigReader reader) {
        List<String> values = reader.strings("origins", MAX_ITEMS);
        if (values == null || values.isEmpty()) {
            throw reader.invalid("origins", "必须填写,允许全部来源时填写 *");
        }
        List<String> origins = values.stream().map(value -> value.strip().toLowerCase(Locale.ROOT)).distinct().toList();
        if (origins.contains(ANY_ORIGIN)) {
            if (origins.size() > 1) {
                throw reader.invalid("origins", "包含 * 时不能再有其他来源");
            }
            return origins;
        }
        return origins.stream().map(origin -> normalize(origin, reader)).distinct().toList();
    }

    /**
     * 按浏览器发出的写法保存,不带默认端口。只有一个来源时,Kong 把填写的值原样写进响应头,写法不同时浏览器会拒绝。
     */
    private static String normalize(String origin, ConfigReader reader) {
        Matcher matcher = ORIGIN.matcher(origin);
        String port = matcher.matches() ? matcher.group(3) : null;
        if (!matcher.matches() || port != null && (Integer.parseInt(port) < 1 || Integer.parseInt(port) > 65535)) {
            throw reader.invalid("origins", "应为 https://域名[:端口] 这样完整的来源,不支持通配和正则");
        }
        String scheme = matcher.group(1);
        String host = scheme + "://" + matcher.group(2);
        if (port == null || Integer.parseInt(port) == (scheme.equals("https") ? 443 : 80)) {
            return host;
        }
        return host + ":" + Integer.parseInt(port);
    }

    private static List<String> methods(ConfigReader reader) {
        List<String> values = reader.strings("methods", METHODS.size());
        if (values == null) {
            return null;
        }
        List<String> methods = values.stream().map(value -> value.strip().toUpperCase(Locale.ROOT)).distinct().toList();
        if (methods.isEmpty() || !METHODS.containsAll(methods)) {
            throw reader.invalid("methods", "只能是 " + String.join("、", METHODS) + " 中的方法,不能为空");
        }
        return methods;
    }

    private static List<String> headers(ConfigReader reader, String field) {
        List<String> values = reader.strings(field, MAX_ITEMS);
        if (values == null) {
            return null;
        }
        List<String> headers = values.stream().map(String::strip).distinct().toList();
        if (headers.isEmpty() || !headers.stream().allMatch(header -> HEADER.matcher(header).matches())) {
            throw reader.invalid(field, "应为请求头的名称,不能为空");
        }
        return headers;
    }

    public boolean allowsAnyOrigin() {
        return origins.contains(ANY_ORIGIN);
    }

    public boolean allowsCredentials() {
        return Boolean.TRUE.equals(credentials);
    }

    @Override
    public Map<String, Object> toMap() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("origins", origins);
        if (methods != null) {
            map.put("methods", methods);
        }
        if (headers != null) {
            map.put("headers", headers);
        }
        if (exposedHeaders != null) {
            map.put("exposedHeaders", exposedHeaders);
        }
        if (credentials != null) {
            map.put("credentials", credentials);
        }
        if (maxAge != null) {
            map.put("maxAge", maxAge);
        }
        return map;
    }
}
