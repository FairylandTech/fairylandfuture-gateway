package com.fairylandfuture.gateway.common.support;

import java.time.Duration;

/**
 * 计算耗时。参数是 {@link System#nanoTime()} 的值。
 */
public final class Elapsed {

    private Elapsed() {
    }

    public static long millisBetween(long start, long end) {
        return Duration.ofNanos(end - start).toMillis();
    }

    public static long millisSince(long start) {
        return millisBetween(start, System.nanoTime());
    }
}
