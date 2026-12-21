package com.fairylandfuture.gateway.interfaces.web.shared;

/**
 * 处理要写入日志的文本。text 可以为 null,这时返回 null。
 */
public final class LogText {

    private LogText() {
    }

    /**
     * 把换行等控制字符换成空格,避免伪造日志。
     */
    public static String singleLine(String text) {
        return text == null ? null : text.replaceAll("\\p{Cntrl}+", " ");
    }

    /**
     * 超过 maxLength 时只保留开头。
     */
    public static String truncate(String text, int maxLength) {
        return text == null || text.length() <= maxLength ? text : text.substring(0, maxLength);
    }
}
