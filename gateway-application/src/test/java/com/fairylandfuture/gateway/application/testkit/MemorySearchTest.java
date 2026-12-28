package com.fairylandfuture.gateway.application.testkit;

import com.fairylandfuture.gateway.domain.model.search.valueobject.SearchKeyword;
import com.fairylandfuture.gateway.domain.model.site.valueobject.SiteSearchHit;
import com.fairylandfuture.gateway.domain.model.upstream.valueobject.UpstreamSearchHit;
import com.fairylandfuture.gateway.domain.model.user.UserDomain;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.fairylandfuture.gateway.application.testkit.Commands.proxy;
import static com.fairylandfuture.gateway.application.testkit.Commands.site;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * 内存里的搜索要与 SiteMapper、UpstreamMapper、UserMapper 的 search 语句结果相同。
 */
class MemorySearchTest {

    private final GatewayFixture gateway = new GatewayFixture();

    private static SearchKeyword keyword(String value) {
        return SearchKeyword.parse(value);
    }

    private void addSite(String name, String externalRef, String... domains) {
        gateway.createSite(site(domains[0], proxy("/", "web")).name(name).externalRef(externalRef)
                .domains(List.of(domains)).build());
    }

    @Test
    void ranksSitesByTheirBestMatch() {
        gateway.createUpstream("web", "web:80");
        addSite("d 博客", "x-shop.example.com", "blog.example.org");
        addSite("c 分店", null, "shop.example.com.cn");
        addSite("shop.example.com", null, "a.example.org");
        addSite("a 商店", null, "www.example.com", "shop.example.com", "eshop.example.com");
        addSite("e 文档", null, "docs.example.org");

        List<SiteSearchHit> hits = gateway.sites.search(keyword("Shop.Example.COM"), null, 10);

        assertThat(hits).extracting(hit -> hit.getName() + " " + hit.getMatchedDomain() + " "
                        + hit.getMatchedDomainCount() + "/" + hit.getDomainCount())
                .as("完全相同的在前,其次是开头相同的,最后是包含的,同一档按名称排序")
                .containsExactly("a 商店 shop.example.com 2/3", "shop.example.com null 0/1",
                        "c 分店 shop.example.com.cn 1/1", "d 博客 null 0/1");
        assertThat(gateway.sites.search(keyword("shop"), null, 2)).hasSize(2);
        assertThat(gateway.sites.search(keyword("example"), 1L, 10)).hasSize(5);
        assertThat(gateway.sites.search(keyword("example"), 2L, 10)).isEmpty();
        assertThat(gateway.sites.search(keyword("e_ample"), null, 10)).as("通配符按字面匹配").isEmpty();
    }

    @Test
    void ranksUpstreamsByNameAndTarget() {
        gateway.createUpstream("orders", "api.internal:8080", "api2.internal:8080");
        gateway.createUpstream("api", "10.0.0.5:80");
        gateway.createUpstream("my-api", "10.0.0.6:80");
        gateway.createUpstream("web", "web.internal:80");

        List<UpstreamSearchHit> hits = gateway.upstreams.search(keyword("api"), 10);

        assertThat(hits).extracting(hit -> hit.getName() + " " + hit.getMatchedTarget())
                .containsExactly("api null", "orders api.internal:8080", "my-api null");
        assertThat(gateway.upstreams.search(keyword("10.0.0.5"), 10)).as("只填写主机也算完全相同")
                .extracting(UpstreamSearchHit::getName).containsExactly("api");
        assertThat(gateway.upstreams.search(keyword("internal:80"), 10)).extracting(UpstreamSearchHit::getName)
                .containsExactly("orders", "web");
    }

    @Test
    void ranksUsersByName() {
        gateway.createUser("Bob");
        gateway.createUser("bobby");
        gateway.createUser("jim-bob");
        gateway.createUser("alice");

        assertThat(gateway.users.search(keyword("BOB"), 10)).extracting(UserDomain::getName)
                .containsExactly("Bob", "bobby", "jim-bob");
        assertThat(gateway.users.search(keyword("b"), 2)).hasSize(2);
    }
}
