package com.fairylandfuture.gateway.common.support;

import java.security.SecureRandom;

/**
 * 密码学安全的随机数。
 */
public final class SecureBytes {

    private static final SecureRandom RANDOM = new SecureRandom();

    private SecureBytes() {
    }

    public static byte[] random(int length) {
        byte[] bytes = new byte[length];
        RANDOM.nextBytes(bytes);
        return bytes;
    }
}
