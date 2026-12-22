package com.fairylandfuture.gateway.infrastructure.persistence.repository;

import com.fairylandfuture.gateway.domain.model.upstream.UpstreamDomain;
import com.fairylandfuture.gateway.domain.model.upstream.valueobject.Target;
import com.fairylandfuture.gateway.infrastructure.InfrastructureTest;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class UpstreamRepositoryTest extends InfrastructureTest {

    private static List<String> targets(UpstreamDomain upstream) {
        return upstream.getTargets().stream().map(Target::toString).toList();
    }

    @Test
    void storesUpstreamsWithTargetsInOrder() {
        long orders = upstream("orders", "z-host:8080", "a-host:9090");
        long billing = upstream("billing", "billing:80");

        assertThat(upstreams.findById(orders)).get().satisfies(found -> {
            assertThat(found.getName()).isEqualTo("orders");
            assertThat(targets(found)).containsExactly("z-host:8080", "a-host:9090");
            assertThat(found.isEnabled()).isTrue();
            assertThat(found.getCreatedAt()).isNotNull();
        });
        assertThat(upstreams.findAll()).extracting(UpstreamDomain::getId).containsExactly(orders, billing);
        assertThat(upstreams.findAll()).extracting(UpstreamRepositoryTest::targets)
                .containsExactly(List.of("z-host:8080", "a-host:9090"), List.of("billing:80"));
        assertThat(upstreams.findIdByName("billing")).contains(billing);
        assertThat(upstreams.findIdByName("missing")).isEmpty();
        assertThat(upstreams.findById(billing + 1)).isEmpty();
        assertThat(upstreams.count()).isEqualTo(2);
    }

    @Test
    void updateReplacesNameAndTargetsOfOneUpstream() {
        long orders = upstream("orders", "a:80", "b:80", "c:80");
        upstream("billing", "billing:80");
        UpstreamDomain upstream = upstreams.findById(orders).orElseThrow();
        upstream.modify("orders-v2", List.of(Target.parse("d:81"), Target.parse("a:80")));

        transaction.executeWithoutResult(status -> upstreams.update(upstream));

        assertThat(upstreams.findById(orders)).get().satisfies(found -> {
            assertThat(found.getName()).isEqualTo("orders-v2");
            assertThat(targets(found)).containsExactly("d:81", "a:80");
        });
        assertThat(upstreams.findAll().getLast()).extracting(UpstreamRepositoryTest::targets)
                .isEqualTo(List.of("billing:80"));
        assertThat(count("upstream_targets")).isEqualTo(3);
    }

    @Test
    void rejectsDuplicateName() {
        upstream("orders", "a:80");
        long billing = upstream("billing", "b:80");

        assertThatThrownBy(() -> upstream("orders", "c:80")).isInstanceOf(DuplicateKeyException.class);
        UpstreamDomain renamed = upstreams.findById(billing).orElseThrow();
        renamed.modify("orders", renamed.getTargets());
        assertThatThrownBy(() -> upstreams.update(renamed)).isInstanceOf(DuplicateKeyException.class);

        assertThat(upstreams.findAll()).extracting(UpstreamDomain::getName).containsExactly("orders", "billing");
        assertThat(count("upstream_targets")).isEqualTo(2);
    }

    @Test
    void listsEachSiteUsingTheUpstreamOnce() {
        long web = upstream("web", "web:80");
        long other = upstream("other", "other:80");
        site("b 站点", ADMIN, List.of("b.example.com"), proxy("/", web), proxy("/api/", web));
        site("a 站点", ADMIN, List.of("a.example.com"), proxy("/", web));
        site("c 站点", ADMIN, List.of("c.example.com"), proxy("/", other));

        assertThat(upstreams.findSiteNamesUsing(web)).containsExactly("a 站点", "b 站点");
        assertThat(upstreams.findSiteNamesUsing(upstream("idle", "idle:80"))).isEmpty();
    }

    @Test
    void cannotRemoveUpstreamInUse() {
        long web = upstream("web", "web:80");
        site("a.example.com", "/", web);

        assertThatThrownBy(() -> upstreams.remove(web)).isInstanceOf(DataIntegrityViolationException.class);

        assertThat(upstreams.findById(web)).get().extracting(UpstreamRepositoryTest::targets)
                .isEqualTo(List.of("web:80"));
    }

    @Test
    void removingUpstreamRemovesItsTargets() {
        long web = upstream("web", "web:80", "web2:80");
        upstream("other", "other:80");

        upstreams.remove(web);

        assertThat(upstreams.findById(web)).isEmpty();
        assertThat(count("upstream_targets")).isOne();
    }
}
