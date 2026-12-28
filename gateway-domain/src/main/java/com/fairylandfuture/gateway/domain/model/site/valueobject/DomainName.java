package com.fairylandfuture.gateway.domain.model.site.valueobject;

import com.fairylandfuture.gateway.common.enums.ErrorCode;
import com.fairylandfuture.gateway.common.exception.DomainException;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.EqualsAndHashCode;
import lombok.Getter;

import java.net.IDN;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * 域名。统一为小写的 punycode。
 */
@Getter
@EqualsAndHashCode
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public final class DomainName {

    private static final Pattern NUMERIC_TAIL = Pattern.compile(".*\\.\\d+");

    private static final int SUMMARY_SIZE = 10;
    private final String value;

    /**
     * 校验并规范化调用方输入的域名。
     */
    public static DomainName parse(String input) {
        String domain = input == null ? "" : input.strip();
        if (domain.startsWith("*")) {
            throw invalid("暂不支持泛域名:", input);
        }
        String ascii;
        try {
            ascii = IDN.toASCII(domain, IDN.USE_STD3_ASCII_RULES).toLowerCase();
        } catch (IllegalArgumentException e) {
            throw invalid("域名格式不正确:", input);
        }
        if (!ascii.contains(".") || ascii.endsWith(".") || ascii.length() > 253
                || NUMERIC_TAIL.matcher(ascii).matches()) {
            throw invalid("域名格式不正确:", input);
        }
        return new DomainName(ascii);
    }

    private static DomainException invalid(String reason, String input) {
        return DomainException.invalid(ErrorCode.DOMAIN_INVALID, reason + input,
                Map.of("domains", List.of(String.valueOf(input))));
    }

    /**
     * 解析一个站点的全部域名,不允许重复。
     */
    public static List<DomainName> parseAll(List<String> inputs) {
        List<DomainName> domains = inputs.stream().map(DomainName::parse).toList();
        if (domains.stream().distinct().count() != domains.size()) {
            throw DomainException.invalid("域名重复");
        }
        return domains;
    }

    /**
     * 由已经规范化的值还原,例如从数据库读取时。
     */
    public static DomainName restore(String value) {
        return new DomainName(value);
    }

    /**
     * 用于日志。域名很多时只列出前几个。
     */
    public static String summarize(List<DomainName> domains) {
        String listed = domains.stream().limit(SUMMARY_SIZE).map(DomainName::getValue).collect(Collectors.joining("、"));
        return domains.size() <= SUMMARY_SIZE ? listed : listed + " 等 " + domains.size() + " 个";
    }

    @Override
    public String toString() {
        return value;
    }
}
