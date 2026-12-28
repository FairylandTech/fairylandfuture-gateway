package com.fairylandfuture.gateway.application.testkit;

import com.fairylandfuture.gateway.common.support.Pem;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.IssuedCertificate;

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 用测试 CA 签发真正能解析的证书:应用层会读取证书的有效期,不能用随便一段文字代替。
 * 只用 JDK 自己编码 X.509,因为 gateway-application 的测试没有 Bouncy Castle。
 */
public final class TestCertificates {

    private static final String ECDSA_WITH_SHA256 = "1.2.840.10045.4.3.2";
    private static final String COMMON_NAME = "2.5.4.3";
    private static final DateTimeFormatter UTC_TIME = DateTimeFormatter.ofPattern("yyMMddHHmmss'Z'")
            .withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter GENERALIZED_TIME = DateTimeFormatter.ofPattern("yyyyMMddHHmmss'Z'")
            .withZone(ZoneOffset.UTC);
    private static final AtomicLong SERIAL = new AtomicLong(1);
    private static final KeyPair CA_KEY = keyPair();
    private static final String CA_NAME = "Fake ACME CA";
    private static final String CA_CERTIFICATE = certificate(CA_NAME, CA_KEY.getPublic(),
            Instant.now().minus(Duration.ofDays(1)), Instant.now().plus(Duration.ofDays(3650)));

    private TestCertificates() {
    }

    /**
     * 现在起 90 天有效的证书。
     */
    public static IssuedCertificate issue(String domain) {
        Instant now = Instant.now();
        return issue(domain, now, now.plus(Duration.ofDays(90)));
    }

    /**
     * 证书链里是域名的证书和 CA 的证书,每次签发的证书和私钥都不同。有效期精确到秒。
     */
    public static IssuedCertificate issue(String domain, Instant notBefore, Instant notAfter) {
        KeyPair key = keyPair();
        return new IssuedCertificate(domain, certificate(domain, key.getPublic(), notBefore, notAfter) + CA_CERTIFICATE,
                Pem.encode(key.getPrivate()));
    }

    private static KeyPair keyPair() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
            generator.initialize(new ECGenParameterSpec("secp256r1"));
            return generator.generateKeyPair();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * 由测试 CA 签名的 X.509 v3 证书,没有扩展,PEM 格式。
     */
    private static String certificate(String subject, PublicKey publicKey, Instant notBefore, Instant notAfter) {
        byte[] algorithm = sequence(oid(ECDSA_WITH_SHA256));
        byte[] body = sequence(
                tagged(0xA0, integer(BigInteger.TWO)),
                integer(BigInteger.valueOf(SERIAL.getAndIncrement())),
                algorithm,
                name(CA_NAME),
                sequence(time(notBefore), time(notAfter)),
                name(subject),
                publicKey.getEncoded());
        byte[] signature = sign(CA_KEY.getPrivate(), body);
        byte[] der = sequence(body, algorithm, tagged(0x03, new byte[]{0}, signature));
        return "-----BEGIN CERTIFICATE-----\n"
                + Base64.getMimeEncoder(64, new byte[]{'\n'}).encodeToString(der)
                + "\n-----END CERTIFICATE-----\n";
    }

    private static byte[] sign(PrivateKey key, byte[] content) {
        try {
            Signature signature = Signature.getInstance("SHA256withECDSA");
            signature.initSign(key);
            signature.update(content);
            return signature.sign();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] name(String commonName) {
        return sequence(tagged(0x31, sequence(oid(COMMON_NAME),
                tagged(0x0C, commonName.getBytes(StandardCharsets.UTF_8)))));
    }

    /**
     * 2050 年以前用 UTCTime,以后用 GeneralizedTime,X.509 要求这样区分。
     */
    private static byte[] time(Instant instant) {
        boolean utcTime = instant.atZone(ZoneOffset.UTC).getYear() < 2050;
        String text = (utcTime ? UTC_TIME : GENERALIZED_TIME).format(instant);
        return tagged(utcTime ? 0x17 : 0x18, text.getBytes(StandardCharsets.US_ASCII));
    }

    private static byte[] oid(String dotted) {
        String[] arcs = dotted.split("\\.");
        ByteArrayOutputStream content = new ByteArrayOutputStream();
        content.write(Integer.parseInt(arcs[0]) * 40 + Integer.parseInt(arcs[1]));
        for (int i = 2; i < arcs.length; i++) {
            long arc = Long.parseLong(arcs[i]);
            // 每 7 位一个字节,高位在前,除最后一个字节外最高位都是 1
            int shift = 0;
            while (arc >>> (shift + 7) != 0) {
                shift += 7;
            }
            for (; shift >= 0; shift -= 7) {
                content.write((int) (arc >>> shift & 0x7F) | (shift == 0 ? 0 : 0x80));
            }
        }
        return tagged(0x06, content.toByteArray());
    }

    private static byte[] integer(BigInteger value) {
        return tagged(0x02, value.toByteArray());
    }

    private static byte[] sequence(byte[]... items) {
        return tagged(0x30, items);
    }

    /**
     * DER 的一项:标签、长度、内容。
     */
    private static byte[] tagged(int tag, byte[]... contents) {
        ByteArrayOutputStream content = new ByteArrayOutputStream();
        for (byte[] part : contents) {
            content.writeBytes(part);
        }
        ByteArrayOutputStream der = new ByteArrayOutputStream();
        der.write(tag);
        int length = content.size();
        if (length < 0x80) {
            der.write(length);
        } else if (length < 0x100) {
            der.write(0x81);
            der.write(length);
        } else {
            der.write(0x82);
            der.write(length >>> 8);
            der.write(length);
        }
        der.writeBytes(content.toByteArray());
        return der.toByteArray();
    }
}
