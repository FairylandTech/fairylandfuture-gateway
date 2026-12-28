package com.fairylandfuture.gateway.domain.model.site.valueobject;

import com.fairylandfuture.gateway.common.exception.DomainException;
import com.fairylandfuture.gateway.common.support.Cidr;
import lombok.Getter;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 从公网访问管理 API 的域名,由 .env 的 GATEWAY_ADMIN_DOMAIN 指定。页面由单独部署的前端提供(GATEWAY_WEB_URL),manager 不提供页面。
 * 配置有错时抛出异常、拒绝启动,避免生成 Kong 不接受的配置,影响之后的所有修改。
 */
public final class AdminHost {

    private static final Pattern WEB_URL = Pattern.compile("http://([a-z0-9._-]{1,253})(?::([1-9][0-9]{0,4}))?/?");
    private static final Pattern HOST_LABEL = Pattern.compile("[a-z0-9_](?:[a-z0-9_-]*[a-z0-9_])?");
    private static final Pattern NUMERIC_TAIL = Pattern.compile("(?:.*\\.)?[0-9]+");

    private final DomainName name;
    /**
     * 允许访问的 IP 或网段,为空时不限制。
     */
    @Getter
    private final List<String> allow;
    private final String webUrl;

    /**
     * 没有单独部署的前端。
     */
    public AdminHost(String name, List<String> allow) {
        this(name, allow, null);
    }

    /**
     * 没有设置管理域名时 webUrl 不起作用,但仍然检查格式。
     */
    public AdminHost(String name, List<String> allow, String webUrl) {
        this.name = name == null || name.isBlank() ? null : parse(name);
        this.allow = allow == null ? List.of()
                : allow.stream().map(String::strip).filter(value -> !value.isEmpty()).toList();
        this.allow.forEach(AdminHost::checkCidr);
        this.webUrl = webUrl == null || webUrl.isBlank() ? null : parseWebUrl(webUrl);
    }

    private static DomainName parse(String name) {
        try {
            return DomainName.parse(name);
        } catch (DomainException e) {
            throw new IllegalArgumentException("GATEWAY_ADMIN_DOMAIN " + e.getMessage());
        }
    }

    /**
     * 返回 http://主机[:端口],末尾没有 /。错误信息里不带填写的内容,其中可能有密码。
     */
    private static String parseWebUrl(String value) {
        Matcher matcher = WEB_URL.matcher(value.strip().toLowerCase(Locale.ROOT));
        if (!matcher.matches() || !isHost(matcher.group(1))
                || matcher.group(2) != null && Integer.parseInt(matcher.group(2)) > 65535) {
            throw new IllegalArgumentException("GATEWAY_WEB_URL 的格式不正确,应为“http://主机”或“http://主机:端口”,"
                    + "不能带有用户名、路径、查询参数或片段");
        }
        return "http://" + matcher.group(1) + (matcher.group(2) == null ? "" : ":" + matcher.group(2));
    }

    /**
     * 主机名或 IPv4。Kong 会拒绝其他写法。
     */
    private static boolean isHost(String host) {
        return NUMERIC_TAIL.matcher(host).matches() ? Cidr.isIpv4(host)
                : Arrays.stream(host.split("\\.", -1)).allMatch(label -> HOST_LABEL.matcher(label).matches());
    }

    private static void checkCidr(String value) {
        if (!Cidr.isValid(value)) {
            throw new IllegalArgumentException("GATEWAY_ADMIN_ALLOW 的格式不正确,应为 IP 或网段:" + value);
        }
    }

    /**
     * 没有设置时为空。
     */
    public Optional<DomainName> getName() {
        return Optional.ofNullable(name);
    }

    /**
     * 单独部署的前端的地址,例如 http://admin-web:8080。管理域名除 /api/ 和 API 文档以外的路径都转给它。
     * 为空时管理域名不提供页面。
     */
    public Optional<String> getWebUrl() {
        return Optional.ofNullable(webUrl);
    }

    public boolean matches(DomainName domain) {
        return domain.equals(name);
    }
}
