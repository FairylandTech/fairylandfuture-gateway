package com.fairylandfuture.gateway.domain.model.search.valueobject;

import com.fairylandfuture.gateway.common.exception.DomainException;
import lombok.EqualsAndHashCode;
import lombok.Getter;

import java.util.Locale;
import java.util.Optional;

/**
 * 搜索的关键字,按包含匹配,不区分大小写。已经去掉首尾空格并转为小写。
 * 域名最长 253 个字符,关键字也不能超过它。
 */
@Getter
@EqualsAndHashCode
public final class SearchKeyword {

    public static final int MAX_LENGTH = 253;

    private final String value;

    private SearchKeyword(String value) {
        this.value = value;
    }

    /**
     * 必须有内容。
     */
    public static SearchKeyword parse(String input) {
        return parseOptional(input).orElseThrow(() -> DomainException.invalid("搜索的内容不能为空"));
    }

    /**
     * 没有内容时返回空,表示不按关键字筛选。
     */
    public static Optional<SearchKeyword> parseOptional(String input) {
        String value = input == null ? "" : input.strip().toLowerCase(Locale.ROOT);
        if (value.length() > MAX_LENGTH) {
            throw DomainException.invalid("搜索的内容最长 " + MAX_LENGTH + " 个字符");
        }
        return value.isEmpty() ? Optional.empty() : Optional.of(new SearchKeyword(value));
    }

    @Override
    public String toString() {
        return value;
    }
}
