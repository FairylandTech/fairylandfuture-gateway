package com.fairylandfuture.gateway.common.support;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * 计算哈希。
 */
public final class Hashes {

    private Hashes() {
    }

    /**
     * 用于边读边算,例如上传大文件时。
     */
    public static MessageDigest newSha256() {
        return digest("SHA-256");
    }

    public static byte[] sha256(String text) {
        return newSha256().digest(text.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * 只用来比较内容是否相同,不能用于安全目的。
     */
    public static String md5Hex(String text) {
        return HexFormat.of().formatHex(digest("MD5").digest(text.getBytes(StandardCharsets.UTF_8)));
    }

    private static MessageDigest digest(String algorithm) {
        try {
            return MessageDigest.getInstance(algorithm);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
