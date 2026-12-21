package com.fairylandfuture.gateway.common.trace;

import org.slf4j.MDC;

import java.util.UUID;

/**
 * 一次请求或一轮后台任务的 trace id,自动出现在这期间的每行日志里。
 * 只对当前线程有效:新开线程时要在新线程里重新调用 {@link #start}。
 */
public final class Trace {

    /**
     * application.yml 里的 logging.pattern.correlation 使用这个名字。
     */
    private static final String KEY = "traceId";

    private Trace() {
    }

    /**
     * 关闭返回值时结束。
     */
    public static MDC.MDCCloseable start() {
        return start(newId());
    }

    public static MDC.MDCCloseable start(String id) {
        return MDC.putCloseable(KEY, id);
    }

    /**
     * 32 个十六进制字符,与 Kong 的请求 id 格式相同。
     */
    public static String newId() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    /**
     * 没有开始时为 null。
     */
    public static String currentId() {
        return MDC.get(KEY);
    }
}
