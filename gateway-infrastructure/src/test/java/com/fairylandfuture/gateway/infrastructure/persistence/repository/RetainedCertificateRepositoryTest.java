package com.fairylandfuture.gateway.infrastructure.persistence.repository;

import com.fairylandfuture.gateway.common.enums.CertificateState;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.CertificateStatus;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.IssuedCertificate;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.UnconfirmedCertificate;
import com.fairylandfuture.gateway.domain.model.site.valueobject.DomainName;
import com.fairylandfuture.gateway.infrastructure.InfrastructureTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

/**
 * 移除域名后保留的证书:保留哪些、谁能再次使用、什么时候清理。
 */
class RetainedCertificateRepositoryTest extends InfrastructureTest {

    private static final String DOMAIN = "a.example.com";

    private long web;

    private static Instant in(Duration duration) {
        // Postgres 只保存到微秒
        return Instant.now().plus(duration).truncatedTo(ChronoUnit.MICROS);
    }

    private static Instant removedAfter() {
        return in(Duration.ofDays(-7));
    }

    @BeforeEach
    void createUpstream() {
        web = upstream("web", "web:80");
    }

    @Test
    void retainsOnlyValidCertificatesOfTheGivenDomains() {
        long alice = user("alice");
        site("站点", alice, List.of(DOMAIN, "kept.example.com", "expired.example.com", "none.example.com"),
                proxy("/", web));
        certificate(DOMAIN, in(Duration.ofDays(60)));
        certificate("kept.example.com", in(Duration.ofDays(60)));
        certificate("expired.example.com", in(Duration.ofDays(-1)));

        certificates.retain(domains(DOMAIN, "expired.example.com", "none.example.com"));

        assertThat(jdbc.sql("select owner_id || ' ' || domain || ' ' || chain from retained_certificates")
                .query(String.class).list()).containsExactly(alice + " " + DOMAIN + " CHAIN " + DOMAIN + "\n");
    }

    @Test
    void reusesTheCertificateWhenTheDomainComesBack() {
        long id = site("站点", ADMIN, List.of(DOMAIN, "b.example.com"), proxy("/", web));
        certificate(DOMAIN, in(Duration.ofDays(60)));
        certificates.confirmAll();
        CertificateStatus before = status(DOMAIN);
        remove(id, DOMAIN);

        sites.addDomains(id, domains(DOMAIN));
        certificates.reuseRetained(id, removedAfter());

        assertThat(certificates.findAll())
                .extracting(IssuedCertificate::getDomain, IssuedCertificate::getChain, IssuedCertificate::getPrivateKey)
                .containsExactly(tuple(DOMAIN, "CHAIN " + DOMAIN + "\n", "KEY " + DOMAIN + "\n"));
        assertThat(status(DOMAIN).getState()).isEqualTo(CertificateState.ACTIVE);
        assertThat(status(DOMAIN).getNextAttemptAt()).as("按原来的时间续期").isEqualTo(before.getNextAttemptAt());
        assertThat(certificates.findDue(DIRECTORY, Instant.now())).doesNotContain(DOMAIN);
        assertThat(certificates.findRenewalCandidates(DIRECTORY, in(Duration.ofMinutes(1)))).hasSize(1);
        assertThat(certificates.findUnconfirmed()).as("同样要等 Kong 接受")
                .extracting(UnconfirmedCertificate::getDomain, UnconfirmedCertificate::hasPrevious)
                .containsExactly(tuple(DOMAIN, false));
        assertThat(count("retained_certificates")).isZero();
    }

    @Test
    void sameOwnerCanReuseItOnAnotherSite() {
        long first = site(DOMAIN, "/", web);
        certificate(DOMAIN, in(Duration.ofDays(60)));
        certificates.retain(domains(DOMAIN));
        sites.remove(first);
        long second = site(DOMAIN, "/", web);

        certificates.reuseRetained(second, removedAfter());

        assertThat(certificates.findAll()).extracting(IssuedCertificate::getDomain).containsExactly(DOMAIN);
    }

    @Test
    void anotherUserCannotReuseIt() {
        long first = site(DOMAIN, "/", web);
        certificate(DOMAIN, in(Duration.ofDays(60)));
        certificates.retain(domains(DOMAIN));
        sites.remove(first);
        long bobs = site("bob 的", user("bob"), List.of(DOMAIN), proxy("/", web));

        certificates.reuseRetained(bobs, removedAfter());

        assertThat(certificates.findStatus(DOMAIN)).isEmpty();
        assertThat(count("retained_certificates")).isOne();
    }

    @Test
    void doesNotReuseCertificatesRemovedTooLongAgoOrExpired() {
        long id = site("站点", ADMIN, List.of("old.example.com", "expired.example.com"), proxy("/", web));
        certificate("old.example.com", in(Duration.ofDays(60)));
        certificate("expired.example.com", in(Duration.ofDays(60)));
        certificates.retain(domains("old.example.com", "expired.example.com"));
        sites.removeDomain(id, DomainName.parse("old.example.com"));
        sites.removeDomain(id, DomainName.parse("expired.example.com"));
        jdbc.sql("update retained_certificates set removed_at = now() - interval '169 hours' where domain = 'old.example.com'")
                .update();
        jdbc.sql("update retained_certificates set expires_at = now() - interval '1 second' where domain = 'expired.example.com'")
                .update();

        sites.addDomains(id, domains("old.example.com", "expired.example.com"));
        certificates.reuseRetained(id, removedAfter());

        assertThat(certificates.findAll()).isEmpty();
    }

    /**
     * 新签发的证书比以前保留的新,不能被覆盖。
     */
    @Test
    void doesNotReplaceAnExistingRecord() {
        long id = site(DOMAIN, "/", web);
        certificate(DOMAIN, in(Duration.ofDays(60)));
        certificates.retain(domains(DOMAIN));

        certificates.reuseRetained(id, removedAfter());

        assertThat(certificates.findAll()).hasSize(1);
        assertThat(count("retained_certificates")).isOne();
    }

    @Test
    void retainingAgainReplacesTheEarlierCopy() {
        long id = site(DOMAIN, "/", web);
        certificate(DOMAIN, in(Duration.ofDays(30)));
        certificates.retain(domains(DOMAIN));
        jdbc.sql("update retained_certificates set removed_at = now() - interval '169 hours'").update();
        Instant expiresAt = in(Duration.ofDays(90));
        certificates.saveIssued(new IssuedCertificate(DOMAIN, "newer", "newer key"), DIRECTORY, expiresAt,
                in(Duration.ofDays(60)));

        certificates.retain(domains(DOMAIN));
        remove(id, DOMAIN);
        sites.addDomains(id, domains(DOMAIN));
        certificates.reuseRetained(id, removedAfter());

        assertThat(certificates.findAll()).extracting(IssuedCertificate::getChain, IssuedCertificate::getPrivateKey)
                .containsExactly(tuple("newer", "newer key"));
        assertThat(status(DOMAIN).getExpiresAt()).isEqualTo(expiresAt);
    }

    @Test
    void purgesCertificatesThatAreTooOldOrExpired() {
        List<String> names = List.of("old.example.com", "expired.example.com", "kept.example.com");
        site("站点", ADMIN, names, proxy("/", web));
        names.forEach(name -> certificate(name, in(Duration.ofDays(60))));
        certificates.retain(domains(names.toArray(String[]::new)));
        assertThat(certificates.purgeRetained(removedAfter())).isZero();
        jdbc.sql("update retained_certificates set removed_at = now() - interval '169 hours' where domain = 'old.example.com'")
                .update();
        jdbc.sql("update retained_certificates set expires_at = now() - interval '1 second' where domain = 'expired.example.com'")
                .update();

        assertThat(certificates.purgeRetained(removedAfter())).isEqualTo(2);

        assertThat(jdbc.sql("select domain from retained_certificates").query(String.class).list())
                .containsExactly("kept.example.com");
    }

    @Test
    void removingUserRemovesTheirRetainedCertificates() {
        long bob = user("bob");
        long bobs = site("bob 的", bob, List.of("bob.example.com"), proxy("/", web));
        long admins = site(DOMAIN, "/", web);
        certificate("bob.example.com", in(Duration.ofDays(60)));
        certificate(DOMAIN, in(Duration.ofDays(60)));
        certificates.retain(domains("bob.example.com", DOMAIN));
        sites.remove(bobs);
        sites.remove(admins);

        users.remove(users.findById(bob).orElseThrow());

        assertThat(jdbc.sql("select domain from retained_certificates").query(String.class).list())
                .containsExactly(DOMAIN);
    }

    private static List<DomainName> domains(String... names) {
        return DomainName.parseAll(List.of(names));
    }

    /**
     * 与应用层移除域名的顺序相同:先保留,再移除。
     */
    private void remove(long siteId, String domain) {
        certificates.retain(domains(domain));
        sites.removeDomain(siteId, DomainName.parse(domain));
    }

    private CertificateStatus status(String domain) {
        return certificates.findStatus(domain).orElseThrow();
    }
}
