package com.fairylandfuture.gateway.application.testkit;

import java.util.Locale;

/**
 * 搜索时一段文字与关键字的匹配程度,与 SiteMapper.search 的排序规则相同。关键字已经是小写,其中的 % 和 _ 按字面匹配。
 */
final class Matching {

    static final int EXACT = 0;
    static final int PREFIX = 1;
    static final int CONTAINS = 2;
    static final int NONE = 3;

    private Matching() {
    }

    /**
     * 不区分大小写,相当于 lower(text) = keyword 和 ilike。text 为 null 时不匹配。
     */
    static int rank(String text, String keyword) {
        return text == null ? NONE : rankExactCase(text.toLowerCase(Locale.ROOT), keyword);
    }

    /**
     * 区分大小写,相当于 = 和 like。用于域名和后端地址,它们保存时已经是小写。
     */
    static int rankExactCase(String text, String keyword) {
        if (text.equals(keyword)) {
            return EXACT;
        }
        if (text.startsWith(keyword)) {
            return PREFIX;
        }
        return text.contains(keyword) ? CONTAINS : NONE;
    }
}
