package com.fairylandfuture.gateway.infrastructure.persistence.repository;

import com.fairylandfuture.gateway.common.enums.CertificateState;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.CertificateStatus;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.IssuedCertificate;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.UnconfirmedCertificate;
import com.fairylandfuture.gateway.domain.model.site.SiteDomain;
import com.fairylandfuture.gateway.domain.model.site.valueobject.DomainName;
import com.fairylandfuture.gateway.infrastructure.InfrastructureTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

/**
 * 证书的保存、待 Kong 确认和换回原来的证书,以及域名移除时证书随之删除。
 */
class CertificateRepositoryTest extends InfrastructureTest {

    private static final String DOMAIN = "a.example.com";
    private static final String OTHER_DOMAIN = "b.example.com";

    private long siteId;

    private static Instant in(Duration duration) {
        // Postgres 只保存到微秒
        return Instant.now().plus(duration).truncatedTo(ChronoUnit.MICROS);
    }

    private static String key(String version) {
        return "-----BEGIN PRIVATE KEY-----\n" + version + "\n-----END PRIVATE KEY-----\n";
    }

    @BeforeEach
    void createSite() {
        long web = upstream("web", "web:80");
        siteId = site("站点", ADMIN, List.of(OTHER_DOMAIN, DOMAIN), proxy("/", web));
        certificates.createMissing("admin.example.com");
    }

    @Test
    void storesPrivateKeysEncrypted() {
        save(DOMAIN, "v1", DIRECTORY, in(Duration.ofDays(90)));
        save("admin.example.com", "admin", DIRECTORY, in(Duration.ofDays(90)));

        assertThat(jdbc.sql("select private_key from certificates where domain = ?").param(DOMAIN)
                .query(byte[].class).single())
                .satisfies(stored -> assertThat(new String(stored, StandardCharsets.ISO_8859_1))
                        .doesNotContain("PRIVATE KEY", "v1"));
        assertThat(certificates.findAll()).as("按域名排列,没有证书的域名不在内")
                .extracting(IssuedCertificate::getDomain, IssuedCertificate::getChain, IssuedCertificate::getPrivateKey)
                .containsExactly(tuple(DOMAIN, "chain v1", key("v1")),
                        tuple("admin.example.com", "chain admin", key("admin")));
    }

    /**
     * 密文与域名绑定,挪到另一个域名上不能使用。
     */
    @Test
    void privateKeyMovedToAnotherDomainCannotBeRead() {
        save(DOMAIN, "v1", DIRECTORY, in(Duration.ofDays(90)));
        save(OTHER_DOMAIN, "w1", DIRECTORY, in(Duration.ofDays(90)));
        jdbc.sql("""
                update certificates set private_key = (select private_key from certificates where domain = 'a.example.com')
                where domain = 'b.example.com'""").update();

        assertThatThrownBy(certificates::findAll).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(OTHER_DOMAIN);
    }

    @Test
    void newCertificateAwaitsConfirmation() {
        Instant expiresAt = in(Duration.ofDays(90));
        Instant renewAt = in(Duration.ofDays(60));

        certificates.saveIssued(new IssuedCertificate(DOMAIN, "chain v1", key("v1")), DIRECTORY, expiresAt, renewAt);

        assertThat(status(DOMAIN)).satisfies(status -> {
            assertThat(status.getExpiresAt()).isEqualTo(expiresAt);
            assertThat(status.getNextAttemptAt()).isEqualTo(renewAt);
        });
        assertThat(certificates.findUnconfirmed()).singleElement().satisfies(found -> {
            assertThat(found.getDomain()).isEqualTo(DOMAIN);
            assertThat(found.hasPrevious()).isFalse();
        });
    }

    @Test
    void confirmingForgetsTheReplacedCertificates() {
        save(DOMAIN, "v1", DIRECTORY, in(Duration.ofDays(30)));
        certificates.confirmAll();
        save(DOMAIN, "v2", DIRECTORY, in(Duration.ofDays(90)));
        save(OTHER_DOMAIN, "w1", DIRECTORY, in(Duration.ofDays(90)));

        certificates.confirmAll();

        assertThat(certificates.findUnconfirmed()).isEmpty();
        assertThat(jdbc.sql("""
                select count(*) from certificates where unconfirmed or num_nonnulls(previous_directory,
                    previous_chain, previous_private_key, previous_expires_at) > 0""")
                .query(Integer.class).single()).isZero();
        assertThat(certificates.findAll()).extracting(IssuedCertificate::getChain)
                .containsExactly("chain v2", "chain w1");
    }

    /**
     * 原来的证书还没确认就又签发了一张时,保留的仍然是更早的、Kong 接受过的那张。
     */
    @Test
    void keepsTheAcceptedCertificateThroughSeveralUnconfirmedOnes() {
        save(DOMAIN, "v1", DIRECTORY, in(Duration.ofDays(30)));
        certificates.confirmAll();

        save(DOMAIN, "v2", DIRECTORY, in(Duration.ofDays(60)));
        save(DOMAIN, "v3", DIRECTORY, in(Duration.ofDays(90)));

        assertThat(certificates.findUnconfirmed()).singleElement()
                .extracting(UnconfirmedCertificate::getPrevious)
                .extracting(IssuedCertificate::getDomain, IssuedCertificate::getChain, IssuedCertificate::getPrivateKey)
                .containsExactly(DOMAIN, "chain v1", key("v1"));
        assertThat(certificates.findAll()).extracting(IssuedCertificate::getChain).containsExactly("chain v3");
    }

    @Test
    void rejectingRestoresThePreviousCertificate() {
        Instant expiresAt = in(Duration.ofDays(30));
        save(DOMAIN, "v1", DIRECTORY, expiresAt);
        certificates.confirmAll();
        save(DOMAIN, "v2", "acme://production", in(Duration.ofDays(90)));
        save(OTHER_DOMAIN, "w1", DIRECTORY, in(Duration.ofDays(90)));
        Instant next = in(Duration.ofMinutes(15));

        certificates.rejectUnconfirmed(DOMAIN, "Kong 拒绝", next);

        assertThat(certificates.findAll()).extracting(IssuedCertificate::getChain, IssuedCertificate::getPrivateKey)
                .containsExactly(tuple("chain v1", key("v1")), tuple("chain w1", key("w1")));
        assertThat(certificates.findChain(DOMAIN, DIRECTORY)).as("机构也换回来").contains("chain v1");
        assertThat(status(DOMAIN)).satisfies(status -> {
            assertThat(status.getExpiresAt()).isEqualTo(expiresAt);
            assertThat(status.getState()).isEqualTo(CertificateState.ACTIVE);
            assertThat(status.getLastError()).isEqualTo("Kong 拒绝");
            assertThat(status.getNextAttemptAt()).isEqualTo(next);
        });
        assertThat(certificates.countFailures(DOMAIN)).isOne();
        assertThat(certificates.findUnconfirmed()).as("别的域名仍然待确认")
                .extracting(UnconfirmedCertificate::getDomain).containsExactly(OTHER_DOMAIN);
        assertThat(status(OTHER_DOMAIN).getLastError()).isNull();
    }

    @Test
    void rejectingTheFirstCertificateLeavesTheDomainWithoutOne() {
        save(DOMAIN, "v1", DIRECTORY, in(Duration.ofDays(90)));

        certificates.rejectUnconfirmed(DOMAIN, "Kong 拒绝", in(Duration.ofMinutes(15)));

        assertThat(certificates.findAll()).isEmpty();
        assertThat(certificates.findUnconfirmed()).isEmpty();
        assertThat(status(DOMAIN).getState()).isEqualTo(CertificateState.FAILED);
        assertThat(status(DOMAIN).getExpiresAt()).isNull();
        assertThat(certificates.countFailures(DOMAIN)).isOne();
    }

    /**
     * 每次被 Kong 拒绝都在原来的次数上加一,重试的间隔才会逐次变长。
     */
    @Test
    void rejectionsAddUpUntilKongAcceptsACertificate() {
        save(DOMAIN, "v1", DIRECTORY, in(Duration.ofDays(90)));
        certificates.rejectUnconfirmed(DOMAIN, "Kong 拒绝", in(Duration.ofMinutes(15)));
        save(DOMAIN, "v2", DIRECTORY, in(Duration.ofDays(90)));
        assertThat(certificates.countFailures(DOMAIN)).as("重新签好不清零").isOne();
        certificates.rejectUnconfirmed(DOMAIN, "Kong 拒绝", in(Duration.ofHours(1)));
        assertThat(certificates.countFailures(DOMAIN)).isEqualTo(2);

        save(DOMAIN, "v3", DIRECTORY, in(Duration.ofDays(90)));
        save(OTHER_DOMAIN, "w1", DIRECTORY, in(Duration.ofDays(90)));
        certificates.confirmAll();

        assertThat(certificates.countFailures(DOMAIN)).isZero();
        assertThat(certificates.countFailures(OTHER_DOMAIN)).isZero();
        assertThat(status(DOMAIN).getLastError()).isNull();
    }

    @Test
    void rejectingDoesNotTouchAcceptedCertificates() {
        save(DOMAIN, "v1", DIRECTORY, in(Duration.ofDays(90)));
        certificates.confirmAll();

        certificates.rejectUnconfirmed(DOMAIN, "Kong 拒绝", in(Duration.ofMinutes(15)));

        assertThat(certificates.findAll()).extracting(IssuedCertificate::getChain).containsExactly("chain v1");
        assertThat(status(DOMAIN).getLastError()).isNull();
        assertThat(certificates.countFailures(DOMAIN)).isZero();
    }

    @Test
    void removingOneDomainKeepsTheCertificatesOfOthers() {
        save(DOMAIN, "v1", DIRECTORY, in(Duration.ofDays(90)));
        save(OTHER_DOMAIN, "w1", DIRECTORY, in(Duration.ofDays(90)));

        sites.removeDomain(siteId, DomainName.parse(DOMAIN));

        assertThat(certificates.findStatus(DOMAIN)).isEmpty();
        assertThat(certificates.findAll()).extracting(IssuedCertificate::getChain).containsExactly("chain w1");
    }

    @Test
    void editingSiteKeepsCertificatesOfRemainingDomains() {
        save(DOMAIN, "v1", DIRECTORY, in(Duration.ofDays(90)));
        save(OTHER_DOMAIN, "w1", DIRECTORY, in(Duration.ofDays(90)));
        SiteDomain site = sites.findById(siteId).orElseThrow();
        site.modify("改名", ADMIN, DomainName.parseAll(List.of(DOMAIN, "c.example.com")), true, site.getRules(), null);

        transaction.executeWithoutResult(status -> sites.update(site));

        assertThat(certificates.findAll()).extracting(IssuedCertificate::getChain).containsExactly("chain v1");
        assertThat(certificates.findStatus(OTHER_DOMAIN)).isEmpty();
    }

    @Test
    void deletingSiteRemovesItsCertificates() {
        save(DOMAIN, "v1", DIRECTORY, in(Duration.ofDays(90)));

        sites.remove(siteId);

        assertThat(certificates.findAll()).isEmpty();
        assertThat(certificates.findStatus(OTHER_DOMAIN)).isEmpty();
    }

    /**
     * 签发期间域名被移除,签好的证书不能把记录重新建出来。
     */
    @Test
    void savingCertificateOfRemovedDomainDoesNothing() {
        sites.removeDomain(siteId, DomainName.parse(DOMAIN));

        save(DOMAIN, "v1", DIRECTORY, in(Duration.ofDays(90)));

        assertThat(certificates.findStatus(DOMAIN)).isEmpty();
        assertThat(certificates.findAll()).isEmpty();
    }

    private void save(String domain, String version, String directory, Instant expiresAt) {
        certificates.saveIssued(new IssuedCertificate(domain, "chain " + version, key(version)), directory, expiresAt,
                expiresAt.minus(Duration.ofDays(30)));
    }

    private CertificateStatus status(String domain) {
        return certificates.findStatus(domain).orElseThrow();
    }
}
