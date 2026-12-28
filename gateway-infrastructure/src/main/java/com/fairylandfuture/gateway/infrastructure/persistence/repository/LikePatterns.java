package com.fairylandfuture.gateway.infrastructure.persistence.repository;

/**
 * 由搜索的关键字生成 like 的模式。关键字里的 % 和 _ 按字面匹配:Postgres 的 like 默认用反斜杠转义。
 */
final class LikePatterns {

    private LikePatterns() {
    }

    static String contains(String keyword) {
        return "%" + escape(keyword) + "%";
    }

    static String prefix(String keyword) {
        return escape(keyword) + "%";
    }

    private static String escape(String keyword) {
        return keyword.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}
