package com.fairylandfuture.gateway.application.testkit;

import com.fairylandfuture.gateway.domain.model.certificate.valueobject.IssuedCertificate;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class TestCertificatesTest {

    @Test
    void issuesCertificateTheApplicationCanRead() throws Exception {
        Instant notBefore = Instant.parse("2026-01-01T00:00:00Z");
        Instant notAfter = Instant.parse("2051-06-30T12:34:56Z");

        IssuedCertificate issued = TestCertificates.issue("a.example.com", notBefore, notAfter);

        X509Certificate leaf = issued.leaf();
        assertThat(leaf.getSubjectX500Principal().getName()).isEqualTo("CN=a.example.com");
        assertThat(leaf.getNotBefore().toInstant()).isEqualTo(notBefore);
        assertThat(leaf.getNotAfter().toInstant()).as("2050 年以后的时间").isEqualTo(notAfter);
        List<X509Certificate> chain = CertificateFactory.getInstance("X.509")
                .generateCertificates(new ByteArrayInputStream(issued.getChain().getBytes(StandardCharsets.US_ASCII)))
                .stream().map(X509Certificate.class::cast).toList();
        assertThat(chain).as("域名的证书和 CA 的证书").hasSize(2);
        leaf.verify(chain.getLast().getPublicKey());
        assertKeyMatches(leaf, issued.getPrivateKey());
    }

    @Test
    void everyCertificateIsDifferent() {
        IssuedCertificate first = TestCertificates.issue("a.example.com");
        IssuedCertificate second = TestCertificates.issue("a.example.com");

        assertThat(second.getChain()).isNotEqualTo(first.getChain());
        assertThat(second.getPrivateKey()).isNotEqualTo(first.getPrivateKey());
        assertThat(first.leaf().getNotAfter().toInstant())
                .isCloseTo(Instant.now().plus(90, ChronoUnit.DAYS), within(1, ChronoUnit.MINUTES));
    }

    private static void assertKeyMatches(X509Certificate certificate, String pem) throws Exception {
        String body = pem.replaceAll("-----[A-Z ]+-----|\\s", "");
        PrivateKey key = KeyFactory.getInstance("EC")
                .generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(body)));
        Signature signature = Signature.getInstance("SHA256withECDSA");
        signature.initSign(key);
        signature.update((byte) 1);
        byte[] signed = signature.sign();
        signature.initVerify(certificate.getPublicKey());
        signature.update((byte) 1);
        assertThat(signature.verify(signed)).isTrue();
    }
}
