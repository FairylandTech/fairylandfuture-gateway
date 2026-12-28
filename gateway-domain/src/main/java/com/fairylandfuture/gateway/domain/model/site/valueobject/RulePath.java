package com.fairylandfuture.gateway.domain.model.site.valueobject;

import com.fairylandfuture.gateway.common.exception.DomainException;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.EqualsAndHashCode;
import lombok.Getter;

import java.util.List;
import java.util.regex.Pattern;

/**
 * 规则匹配的路径前缀。
 */
@Getter
@EqualsAndHashCode
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public final class RulePath {

    /**
     * 只接受普通前缀。Kong 把 ~ 开头的值当作正则,正则的优先级会盖过证书验证路由。
     */
    private static final Pattern FORMAT = Pattern.compile("/(?:[A-Za-z0-9._~-]+/)*[A-Za-z0-9._~-]*");
    private static final Pattern DOT_SEGMENT = Pattern.compile("(?:.*/)?\\.{1,2}(?:/.*)?");
    private static final String ACME_PATH = "/.well-known/acme-challenge";

    private final String value;

    public static RulePath parse(String path) {
        if (path == null || path.length() > 200
                || !FORMAT.matcher(path).matches() || DOT_SEGMENT.matcher(path).matches()) {
            throw DomainException.invalid("路径应以 / 开头,只能包含字母、数字和 . _ ~ - /:" + path);
        }
        if (path.startsWith(ACME_PATH)) {
            throw DomainException.invalid("该路径保留给证书验证:" + path);
        }
        return new RulePath(path);
    }

    /**
     * 解析一个站点的全部路径,不允许重复。
     */
    public static List<RulePath> parseAll(List<String> inputs) {
        List<RulePath> paths = inputs.stream().map(RulePath::parse).toList();
        if (paths.stream().distinct().count() != paths.size()) {
            throw DomainException.invalid("规则的路径重复");
        }
        return paths;
    }

    public static RulePath restore(String value) {
        return new RulePath(value);
    }

    public boolean isRoot() {
        return value.equals("/");
    }

    public boolean endsWithSlash() {
        return value.endsWith("/");
    }

    /**
     * 末尾带 / 的写法,匹配它下面的全部路径。
     */
    public RulePath withSlash() {
        return endsWithSlash() ? this : new RulePath(value + "/");
    }

    /**
     * 末尾不带 / 的写法。根路径没有这种写法,返回它自己。
     */
    public RulePath withoutSlash() {
        return isRoot() || !endsWithSlash() ? this : new RulePath(value.substring(0, value.length() - 1));
    }

    @Override
    public String toString() {
        return value;
    }
}
