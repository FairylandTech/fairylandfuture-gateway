package com.fairylandfuture.gateway.infrastructure.shared;

import com.fairylandfuture.gateway.common.support.SecureBytes;
import com.fairylandfuture.gateway.infrastructure.config.GatewayProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.HexFormat;

/**
 * 用主密钥加密要存入数据库的私钥(AES-256-GCM)。
 */
@Component
@RequiredArgsConstructor
public class SecretCipher {

    private static final String ALGORITHM = "AES/GCM/NoPadding";
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;

    private final GatewayProperties properties;

    /**
     * owner 是密文所属的对象。解密时必须一致,防止把一条记录的密文挪到另一条上使用。
     */
    public byte[] encrypt(String owner, String plain) {
        byte[] iv = SecureBytes.random(IV_BYTES);
        try {
            byte[] encrypted = cipher(Cipher.ENCRYPT_MODE, owner, iv).doFinal(plain.getBytes(StandardCharsets.UTF_8));
            byte[] result = Arrays.copyOf(iv, IV_BYTES + encrypted.length);
            System.arraycopy(encrypted, 0, result, IV_BYTES, encrypted.length);
            return result;
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("加密失败", e);
        }
    }

    public String decrypt(String owner, byte[] data) {
        try {
            byte[] iv = Arrays.copyOf(data, IV_BYTES);
            byte[] plain = cipher(Cipher.DECRYPT_MODE, owner, iv).doFinal(data, IV_BYTES, data.length - IV_BYTES);
            return new String(plain, StandardCharsets.UTF_8);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("私钥解密失败,请检查 GATEWAY_MASTER_KEY 是否与数据库匹配:" + owner, e);
        }
    }

    private Cipher cipher(int mode, String owner, byte[] iv) throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance(ALGORITHM);
        cipher.init(mode, key(), new GCMParameterSpec(TAG_BITS, iv));
        cipher.updateAAD(owner.getBytes(StandardCharsets.UTF_8));
        return cipher;
    }

    private SecretKeySpec key() {
        return new SecretKeySpec(HexFormat.of().parseHex(properties.getMasterKey()), "AES");
    }
}
