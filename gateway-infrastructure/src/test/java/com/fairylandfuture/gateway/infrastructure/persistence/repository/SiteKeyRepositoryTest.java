package com.fairylandfuture.gateway.infrastructure.persistence.repository;

import com.fairylandfuture.gateway.domain.model.site.SiteKeyDomain;
import com.fairylandfuture.gateway.domain.model.site.valueobject.SiteAccessKey;
import com.fairylandfuture.gateway.domain.model.site.valueobject.SiteKeySecret;
import com.fairylandfuture.gateway.infrastructure.InfrastructureTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

/**
 * 站点的访问密钥。Kong 需要原文,所以加密保存而不是只存哈希。
 */
class SiteKeyRepositoryTest extends InfrastructureTest {

    private long first;
    private long second;

    @BeforeEach
    void createSites() {
        long web = upstream("web", "web:80");
        first = site("a.example.com", "/", web);
        second = site("b.example.com", "/", web);
    }

    @Test
    void storesSecretEncryptedAndReadsItBack() {
        SiteKeySecret secret = SiteKeySecret.generate();

        long id = siteKeys.add(first, "ci", secret);

        assertThat(jdbc.sql("select secret from site_keys").query(byte[].class).single())
                .satisfies(stored -> assertThat(new String(stored, StandardCharsets.ISO_8859_1))
                        .doesNotContain(secret.getValue()));
        assertThat(siteKeys.findAllWithSecret()).singleElement().satisfies(key -> {
            assertThat(key.getId()).isEqualTo(id);
            assertThat(key.getSiteId()).isEqualTo(first);
            assertThat(key.getSecret().getValue()).isEqualTo(secret.getValue());
        });
        assertThat(siteKeys.find(first, id)).get()
                .extracting(SiteKeyDomain::getName, SiteKeyDomain::getPrefix, SiteKeyDomain::getSiteId)
                .containsExactly("ci", secret.prefix(), first);
    }

    @Test
    void secretMovedToAnotherSiteCannotBeRead() {
        siteKeys.add(first, "ci", SiteKeySecret.generate());
        jdbc.sql("update site_keys set site_id = ?").param(second).update();

        assertThatThrownBy(siteKeys::findAllWithSecret).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void keysBelongToOneSite() {
        long a = siteKeys.add(first, "a", SiteKeySecret.generate());
        long b = siteKeys.add(second, "b", SiteKeySecret.generate());
        long c = siteKeys.add(first, "c", SiteKeySecret.generate());

        assertThat(siteKeys.findAll(first)).extracting(SiteKeyDomain::getId, SiteKeyDomain::getName)
                .containsExactly(tuple(a, "a"), tuple(c, "c"));
        assertThat(siteKeys.findAllWithSecret()).extracting(SiteAccessKey::getId).containsExactly(a, b, c);
        assertThat(siteKeys.find(first, b)).isEmpty();
    }

    @Test
    void removesOneKey() {
        long a = siteKeys.add(first, "a", SiteKeySecret.generate());
        long b = siteKeys.add(first, "b", SiteKeySecret.generate());

        siteKeys.remove(a);

        assertThat(siteKeys.findAll(first)).extracting(SiteKeyDomain::getId).containsExactly(b);
    }

    @Test
    void removingSiteRemovesItsKeys() {
        siteKeys.add(first, "a", SiteKeySecret.generate());
        long kept = siteKeys.add(second, "b", SiteKeySecret.generate());

        sites.remove(first);

        assertThat(siteKeys.findAllWithSecret()).extracting(SiteAccessKey::getId).containsExactly(kept);
    }
}
