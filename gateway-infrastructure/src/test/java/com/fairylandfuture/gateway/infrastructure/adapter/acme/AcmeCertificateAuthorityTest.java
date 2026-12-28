package com.fairylandfuture.gateway.infrastructure.adapter.acme;

import com.fairylandfuture.gateway.common.exception.CertificateAuthorityException;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.IssuedCertificate;
import com.fairylandfuture.gateway.domain.port.CertificateAuthority;
import com.fairylandfuture.gateway.infrastructure.InfrastructureTest;
import com.fairylandfuture.gateway.infrastructure.config.GatewayProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.shredzone.acme4j.Session;
import org.springframework.beans.factory.annotation.Autowired;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

/**
 * 客户端与证书机构的交互,账号和验证应答保存在真实的数据库里。
 * 什么时候申请、失败后等多久再试由 application 决定,不在这里测试。
 */
class AcmeCertificateAuthorityTest extends InfrastructureTest {

    private static final String DOMAIN = "a.example.com";
    private static final FakeAcme acme;
    /**
     * 另一个证书机构,像测试环境和正式环境。
     */
    private static final FakeAcme other;

    static {
        try {
            acme = new FakeAcme();
            other = new FakeAcme();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * 证书机构来验证时读到了应答的标识。
     */
    private final List<String> answered = new CopyOnWriteArrayList<>();
    /**
     * Spring 创建的客户端,使用设置里的地址。
     */
    @Autowired
    private CertificateAuthority configured;
    private CertificateAuthority authority;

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

    @BeforeEach
    void connect() {
        for (FakeAcme fake : List.of(acme, other)) {
            fake.reset();
            // 像证书机构一样读取验证地址的内容。生产中由 interfaces 的接口从同一个仓储读出
            fake.visitor = path -> {
                String token = path.substring(path.lastIndexOf('/') + 1);
                Optional<String> answer = challenges.findKeyAuthorization(token);
                answer.ifPresent(value -> answered.add(token));
                return answer.map(value -> "200 " + value).orElse("404 ");
            };
        }
        authority = client(acme.directory());
    }

    /**
     * 每次都是新的客户端,像重启后的 manager:账号只能来自数据库。
     */
    private CertificateAuthority client(String directory) {
        GatewayProperties.Acme settings = new GatewayProperties.Acme();
        settings.setDirectory(URI.create(directory));
        settings.setTermsAgreed(true);
        GatewayProperties properties = new GatewayProperties();
        properties.setAcme(settings);
        return new AcmeCertificateAuthority(properties, accounts, challenges, new Session(settings.getDirectory()));
    }

    private String accountUrl() {
        return jdbc.sql("select account_url from acme_accounts where directory = ?").param(acme.directory())
                .query(String.class).single();
    }

    /**
     * 证书机构收到了几次这种请求。
     */
    private static long received(FakeAcme fake, String request) {
        return fake.requests.stream().filter(request::equals).count();
    }

    // ---------- 签发 ----------

    @Test
    void issuesCertificateForTheDomain() throws Exception {
        IssuedCertificate issued = authority.issue(DOMAIN, null);

        assertThat(issued.getDomain()).isEqualTo(DOMAIN);
        X509Certificate leaf = issued.leaf();
        assertThat(leaf.getSubjectX500Principal().getName()).isEqualTo("CN=" + DOMAIN);
        assertThat(issued.getChain()).as("包含中间证书").containsPattern("(?s)(BEGIN CERTIFICATE.*){2}");
        assertKeyMatches(leaf, issued.getPrivateKey());
        assertThat(acme.issued).isEqualTo(1);
        assertThat(acme.replaces).as("首次签发不是续期").isEmpty();
    }

    /**
     * 应答的内容由 FakeAcme 核对,不对时签发失败。
     */
    @Test
    void answersTheChallengeOnlyWhileValidating() throws Exception {
        authority.issue(DOMAIN, null);

        assertThat(answered).as("证书机构来验证时能读到应答").hasSize(1);
        assertThat(count("acme_challenges")).as("验证结束后删除").isZero();
    }

    @Test
    void failedValidationIsReportedWithTheReason() {
        acme.unreachable.add(DOMAIN);

        assertThatThrownBy(() -> authority.issue(DOMAIN, null))
                .isInstanceOfSatisfying(CertificateAuthorityException.class,
                        e -> assertThat(e.getRetryAfter()).as("证书机构没有要求等待").isNull())
                .hasMessageContaining("域名验证失败").hasMessageContaining("Connection refused");
        assertThat(acme.issued).isZero();
        assertThat(count("acme_challenges")).as("验证失败后也删除应答").isZero();
    }

    @Test
    void unreachableAuthorityIsReported() throws Exception {
        X509Certificate leaf = authority.issue(DOMAIN, null).leaf();
        CertificateAuthority unreachable = client(DIRECTORY); // 这个地址没有监听

        assertThatThrownBy(() -> unreachable.issue(DOMAIN, null))
                .isInstanceOfSatisfying(CertificateAuthorityException.class,
                        e -> assertThat(e.getRetryAfter()).isNull());
        assertThatThrownBy(() -> unreachable.suggestRenewal(leaf)).isInstanceOf(CertificateAuthorityException.class);
        assertThat(accounts.find(DIRECTORY)).as("没有注册成功的账号不保存").isEmpty();
    }

    /**
     * Retry-After 交给调用方,由它决定下次申请的时间。
     */
    @Test
    void rateLimitTellsWhenToRetry() {
        acme.rateLimited = true;

        assertThatThrownBy(() -> authority.issue(DOMAIN, null))
                .isInstanceOfSatisfying(CertificateAuthorityException.class, e -> assertThat(e.getRetryAfter())
                        .isCloseTo(Instant.now().plus(Duration.ofDays(2)), within(1, ChronoUnit.MINUTES)))
                .hasMessageContaining("too many certificates");
        assertThat(acme.issued).isZero();
    }

    // ---------- 账号 ----------

    @Test
    void registersOneAccountAndReusesIt() throws Exception {
        authority.issue(DOMAIN, null);
        String account = accountUrl();

        client(acme.directory()).issue("b.example.com", null);

        assertThat(received(acme, "new-account")).isEqualTo(1);
        assertThat(count("acme_accounts")).isOne();
        assertThat(accountUrl()).isEqualTo(account);
        assertThat(acme.issued).isEqualTo(2);
    }

    /**
     * 从测试环境换到正式环境再换回来,两边的账号都留着。
     */
    @Test
    void keepsOneAccountPerDirectory() throws Exception {
        authority.issue(DOMAIN, null);
        client(other.directory()).issue(DOMAIN, null);
        client(acme.directory()).issue("b.example.com", null);

        assertThat(jdbc.sql("select directory from acme_accounts order by id").query(String.class).list())
                .containsExactly(acme.directory(), other.directory());
        assertThat(received(acme, "new-account")).isEqualTo(1);
        assertThat(received(other, "new-account")).isEqualTo(1);
        assertThat(acme.issued).isEqualTo(2);
        assertThat(other.issued).isEqualTo(1);
    }

    @Test
    void storesTheAccountKeyEncrypted() throws Exception {
        authority.issue(DOMAIN, null);

        byte[] stored = jdbc.sql("select private_key from acme_accounts").query(byte[].class).single();
        assertThat(new String(stored, StandardCharsets.ISO_8859_1)).doesNotContain("PRIVATE KEY");
        assertThat(accounts.find(acme.directory()).orElseThrow().getPrivateKey()).contains("PRIVATE KEY");
    }

    /**
     * 证书机构的测试环境会定期清理账号。
     */
    @Test
    void registersAgainWhenAccountWasDeleted() throws Exception {
        IssuedCertificate first = authority.issue(DOMAIN, null);
        String deleted = accountUrl();
        acme.forgetAccounts();

        authority.issue(DOMAIN, first.leaf());

        assertThat(acme.issued).isEqualTo(2);
        assertThat(acme.replaces).as("重新注册后仍然按续期申请").hasSize(1);
        assertThat(count("acme_accounts")).isOne();
        assertThat(accountUrl()).isNotEqualTo(deleted);

        acme.forgetAccounts();
        authority.issue("b.example.com", null);
        assertThat(acme.issued).as("首次签发时也一样").isEqualTo(3);
        assertThat(count("acme_accounts")).isOne();
    }

    // ---------- 续期 ----------

    @Test
    void renewalNamesTheReplacedCertificate() throws Exception {
        IssuedCertificate first = authority.issue(DOMAIN, null);

        IssuedCertificate renewed = authority.issue(DOMAIN, first.leaf());

        assertThat(acme.replaces).hasSize(1);
        assertThat(renewed.getChain()).isNotEqualTo(first.getChain());
        assertThat(renewed.getPrivateKey()).as("新证书使用新的私钥").isNotEqualTo(first.getPrivateKey());
        assertKeyMatches(renewed.leaf(), renewed.getPrivateKey());
    }

    /**
     * 例如旧证书已经被替换过:上次签发成功,但没有保存下来。
     */
    @Test
    void renewsAsPlainOrderWhenReplacesIsRejected() throws Exception {
        IssuedCertificate first = authority.issue(DOMAIN, null);
        acme.rejectReplaces = true;

        IssuedCertificate renewed = authority.issue(DOMAIN, first.leaf());

        assertThat(acme.issued).isEqualTo(2);
        assertThat(renewed.getChain()).isNotEqualTo(first.getChain());
    }

    /**
     * 再按普通订单申请一次也会被限制,还多消耗一次请求。
     */
    @Test
    void rateLimitedRenewalIsNotRepeatedAsPlainOrder() throws Exception {
        IssuedCertificate first = authority.issue(DOMAIN, null);
        acme.rateLimited = true;
        acme.requests.clear();

        assertThatThrownBy(() -> authority.issue(DOMAIN, first.leaf()))
                .isInstanceOfSatisfying(CertificateAuthorityException.class,
                        e -> assertThat(e.getRetryAfter()).isNotNull());
        assertThat(received(acme, "new-order")).isEqualTo(1);
    }

    @Test
    void suggestsTheRenewalWindowOfTheAuthority() throws Exception {
        X509Certificate leaf = authority.issue(DOMAIN, null).leaf();

        assertThat(authority.suggestRenewal(leaf)).hasValueSatisfying(window ->
                assertThat(window.pointFor(DOMAIN)).isBetween(acme.renewalStart, acme.renewalEnd));

        Instant early = Instant.now().minus(Duration.ofHours(1)).truncatedTo(ChronoUnit.SECONDS);
        acme.renewalStart = early;
        acme.renewalEnd = early;
        assertThat(authority.suggestRenewal(leaf)).as("证书机构可以要求提前续期").hasValueSatisfying(window ->
                assertThat(window.pointFor(DOMAIN)).isEqualTo(early));
    }

    /**
     * 不支持 RFC 9773 的证书机构:没有建议的续期时间,续期按普通订单申请。
     */
    @Test
    void worksWithAuthorityWithoutRenewalInfo() throws Exception {
        acme.renewalInfoSupported = false;
        IssuedCertificate first = authority.issue(DOMAIN, null);

        assertThat(authority.suggestRenewal(first.leaf())).isEmpty();
        authority.issue(DOMAIN, first.leaf());
        assertThat(acme.issued).isEqualTo(2);
        assertThat(acme.replaces).isEmpty();
    }

    // ---------- 设置 ----------

    @Test
    void readsDirectoryAndTermsFromSettings() {
        assertThat(configured).isInstanceOf(AcmeCertificateAuthority.class);
        assertThat(configured.directory()).isEqualTo(DIRECTORY);
        assertThat(configured.termsAgreed()).isTrue();
        assertThat(authority.directory()).isEqualTo(acme.directory());
    }
}
