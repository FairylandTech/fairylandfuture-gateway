package com.fairylandfuture.gateway.infrastructure.persistence.repository;

import com.fairylandfuture.gateway.common.enums.UserRole;
import com.fairylandfuture.gateway.domain.model.search.valueobject.SearchKeyword;
import com.fairylandfuture.gateway.domain.model.site.SiteDomain;
import com.fairylandfuture.gateway.domain.model.site.valueobject.DomainName;
import com.fairylandfuture.gateway.domain.model.site.valueobject.SiteSearchHit;
import com.fairylandfuture.gateway.domain.model.upstream.valueobject.Target;
import com.fairylandfuture.gateway.domain.model.upstream.valueobject.UpstreamSearchHit;
import com.fairylandfuture.gateway.domain.model.user.UserDomain;
import com.fairylandfuture.gateway.infrastructure.InfrastructureTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

/**
 * 搜索站点、后端和用户的三条查询。关键字在领域层已经去掉首尾空格并转成小写,
 * 每一类返回几个、还有没有更多、谁能搜到用户由应用层决定,这里只有查询本身。
 */
class SearchRepositoryTest extends InfrastructureTest {

    private long web;

    private static SearchKeyword keyword(String value) {
        return SearchKeyword.parse(value);
    }

    @BeforeEach
    void createUpstream() {
        web = upstream("web", "web:80");
    }

    @Test
    void findsSitesByNameExternalRefAndDomain() {
        long shop = addSite("Shop Front", ADMIN, "order-1",
                "www.shop.example.com", "other.example.org", "api.shop.example.com");
        long blog = addSite("Blog", ADMIN, "SHOP-42", "blog.example.com");
        addSite("Docs", ADMIN, null, "docs.example.net");

        List<SiteSearchHit> hits = sites.search(keyword("shop"), null, 10);

        // 两个都是开头相同:Blog 是外部标识,Shop Front 是名称。匹配的域名取绑定顺序的第一个,不是字母顺序的第一个
        assertThat(hits).as("同一档按名称排序")
                .extracting(SiteSearchHit::getId, SiteSearchHit::getName, SiteSearchHit::getOwnerName,
                        SiteSearchHit::getExternalRef, SiteSearchHit::getDomainCount, SiteSearchHit::getMatchedDomain,
                        SiteSearchHit::getMatchedDomainCount)
                .containsExactly(tuple(blog, "Blog", "admin", "SHOP-42", 1L, null, 0L),
                        tuple(shop, "Shop Front", "admin", "order-1", 3L, "www.shop.example.com", 2L));
        assertThat(siteNames("example.net")).containsExactly("Docs");
        assertThat(siteNames("order-1")).containsExactly("Shop Front");
        assertThat(sites.search(keyword("other.example"), null, 10))
                .extracting(SiteSearchHit::getMatchedDomain, SiteSearchHit::getMatchedDomainCount)
                .containsExactly(tuple("other.example.org", 1L));
        assertThat(siteNames("nothing")).isEmpty();
    }

    @Test
    void ranksExactThenPrefixThenContains() {
        addSite("Mapi", ADMIN, null, "y.example.com");
        addSite("Payments", ADMIN, null, "api.pay.example.com");
        addSite("Apis", ADMIN, null, "z.example.com");
        addSite("API", ADMIN, null, "x.example.com");

        assertThat(siteNames("api")).containsExactly("API", "Apis", "Payments", "Mapi");
        assertThat(siteNames("api.pay.example.com")).containsExactly("Payments");
    }

    /**
     * 名称、外部标识和域名里最好的一档决定站点的位置。
     */
    @Test
    void ranksSitesByTheirBestMatch() {
        addSite("Zed", ADMIN, "API", "zed.example.com");
        addSite("About api.pay.example.com", ADMIN, null, "about.example.com");
        addSite("Payments", ADMIN, null, "www.pay.example.com", "api.pay.example.com");
        addSite("Apis", ADMIN, null, "apis.example.com");

        assertThat(siteNames("api")).as("外部标识完全相同的排在名称开头相同的前面")
                .containsExactly("Zed", "Apis", "Payments", "About api.pay.example.com");
        assertThat(siteNames("api.pay.example.com")).as("域名完全相同的排在名称包含的前面")
                .containsExactly("Payments", "About api.pay.example.com");
    }

    @Test
    void findsUpstreamsByNameAndTarget() {
        long billing = upstream("billing", "billing:9090");
        long orders = upstream("orders", "orders-a:8080", "orders-b:9090");

        List<UpstreamSearchHit> hits = upstreams.search(keyword(":9090"), 10);

        assertThat(hits).extracting(UpstreamSearchHit::getId, UpstreamSearchHit::getName,
                        SearchRepositoryTest::targets, UpstreamSearchHit::getMatchedTarget)
                .containsExactly(tuple(billing, "billing", List.of("billing:9090"), "billing:9090"),
                        tuple(orders, "orders", List.of("orders-a:8080", "orders-b:9090"), "orders-b:9090"));
        assertThat(upstreams.search(keyword("orders"), 10)).as("名称和两个地址都匹配时,给出第一个地址")
                .extracting(UpstreamSearchHit::getName, UpstreamSearchHit::getMatchedTarget)
                .containsExactly(tuple("orders", "orders-a:8080"));
        assertThat(upstreams.search(keyword("billing"), 10)).extracting(SearchRepositoryTest::targets)
                .containsExactly(List.of("billing:9090"));
        assertThat(upstreamNames("web:80")).containsExactly("web");
        assertThat(upstreamNames("nothing")).isEmpty();
    }

    @Test
    void ranksUpstreamsByNameAndTarget() {
        upstream("orders", "api.internal:8080", "api2.internal:8080");
        upstream("my-api", "10.0.0.6:80");
        upstream("api", "10.0.0.5:80");
        upstream("aaa", "10.0.0.50:80");

        assertThat(upstreams.search(keyword("api"), 10))
                .extracting(UpstreamSearchHit::getName, UpstreamSearchHit::getMatchedTarget)
                .containsExactly(tuple("api", null), tuple("orders", "api.internal:8080"), tuple("my-api", null));
        // 不算的话 aaa 和 api 都是开头相同,按名称 aaa 在前
        assertThat(upstreamNames("10.0.0.5")).as("只填写主机也算完全相同").containsExactly("api", "aaa");
        assertThat(upstreamNames("10.0.0.5:80")).containsExactly("api");
    }

    @Test
    void findsUsersByName() {
        long alice = user("alice");
        user("malice");
        user("alice2");
        user("aalice");
        user("Carol", UserRole.ADMIN);

        List<UserDomain> hits = users.search(keyword("alice"), 10);

        // 按名称排的话 aalice 在最前
        assertThat(hits).as("完全相同、开头相同、包含")
                .extracting(UserDomain::getName).containsExactly("alice", "alice2", "aalice", "malice");
        assertThat(hits.getFirst()).extracting(UserDomain::getId, UserDomain::getRole, UserDomain::isEnabled)
                .containsExactly(alice, UserRole.USER, true);
        assertThat(userNames("admin")).containsExactly("admin");
        assertThat(users.search(keyword("carol"), 10)).as("保存的名称有大写时也能找到")
                .extracting(UserDomain::getName, UserDomain::getRole).containsExactly(tuple("Carol", UserRole.ADMIN));
        assertThat(userNames("nobody")).isEmpty();
    }

    /**
     * 不转义的话,_ 会匹配任意一个字符,% 会匹配全部,结尾的反斜杠会让查询出错。
     */
    @Test
    void matchesWildcardsLiterally() {
        addSite("100%_Off", ADMIN, null, "promo.example.com");
        addSite("100 Off", ADMIN, "a_b", "a-b.example.com");
        user("a_b");
        user("axb");
        upstream("underscore", "a_b:80");
        upstream("letter", "axb:80");

        assertThat(siteNames("100%_")).containsExactly("100%_Off");
        assertThat(siteNames("%")).containsExactly("100%_Off");
        assertThat(siteNames("a_b")).as("外部标识匹配,域名 a-b 不匹配")
                .containsExactly("100 Off");
        assertThat(sites.search(keyword("a_b"), null, 10)).extracting(SiteSearchHit::getMatchedDomain)
                .containsExactly((String) null);
        assertThat(userNames("a_b")).containsExactly("a_b");
        assertThat(upstreamNames("a_b")).containsExactly("underscore");
        assertThat(upstreamNames("%")).isEmpty();
        assertThat(siteNames("\\")).isEmpty();
        assertThat(userNames("\\")).isEmpty();
        assertThat(upstreamNames("\\")).isEmpty();
    }

    /**
     * 应用层多查一个来判断还有没有更多,所以返回的必须是排在最前面的几个。
     */
    @Test
    void returnsTheFirstOnesUpToLimit() {
        for (int i = 1; i <= 3; i++) {
            upstream("svc-" + i, "svc-" + i + ":80");
            addSite("svc-" + i, ADMIN, null, "svc-" + i + ".example.com");
            user("svc-" + i);
        }

        assertThat(upstreamNames("svc", 2)).containsExactly("svc-1", "svc-2");
        assertThat(upstreamNames("svc", 3)).containsExactly("svc-1", "svc-2", "svc-3");
        assertThat(upstreamNames("svc", 4)).hasSize(3);
        assertThat(sites.search(keyword("svc"), null, 2)).extracting(SiteSearchHit::getName)
                .containsExactly("svc-1", "svc-2");
        assertThat(sites.search(keyword("svc"), null, 4)).hasSize(3);
        assertThat(users.search(keyword("svc"), 2)).extracting(UserDomain::getName).containsExactly("svc-1", "svc-2");
        assertThat(users.search(keyword("svc"), 4)).hasSize(3);

        // 按名称 a-svc-3 在前,但它只是包含
        upstream("a-svc-3", "other:80");
        assertThat(upstreamNames("svc-3", 1)).as("先排序再取前几个").containsExactly("svc-3");
    }

    /**
     * 名称、外部标识、域名三种匹配都要按所有者过滤,只过滤域名的话,别人站点的名称仍然搜得到。
     */
    @Test
    void searchesOnlySitesOfTheOwner() {
        long alice = user("alice");
        long bob = user("bob");
        addSite("Alice Shop", alice, "alice-ref", "alice.example.com", "www.alice.example.com");
        addSite("Bob Shop", bob, "bob-ref", "bob.example.com");
        site("admin.example.com", "/", web);

        assertThat(siteNames("example", alice)).containsExactly("Alice Shop");
        assertThat(siteNames("shop", alice)).containsExactly("Alice Shop");
        assertThat(siteNames("alice", alice)).containsExactly("Alice Shop");
        for (String q : List.of("bob", "bob-ref", "bob.example.com", "admin", "测试站点", "web")) {
            assertThat(siteNames(q, alice)).as(q).isEmpty();
        }
        assertThat(sites.search(keyword("example"), alice, 10))
                .extracting(SiteSearchHit::getOwnerName, SiteSearchHit::getMatchedDomain,
                        SiteSearchHit::getMatchedDomainCount, SiteSearchHit::getDomainCount)
                .containsExactly(tuple("alice", "alice.example.com", 2L, 2L));
        assertThat(siteNames("shop", bob)).containsExactly("Bob Shop");
        assertThat(siteNames("example", ADMIN)).as("管理员名下的站点").containsExactly("测试站点");

        assertThat(sites.search(keyword("bob"), null, 10)).as("不限制所有者")
                .extracting(SiteSearchHit::getName, SiteSearchHit::getOwnerName, SiteSearchHit::getMatchedDomain)
                .containsExactly(tuple("Bob Shop", "bob", "bob.example.com"));
        assertThat(siteNames("example", null)).containsExactlyInAnyOrder("Alice Shop", "Bob Shop", "测试站点");
    }

    private static List<String> targets(UpstreamSearchHit hit) {
        return hit.getTargets().stream().map(Target::toString).toList();
    }

    private long addSite(String name, long ownerId, String externalRef, String... domains) {
        return sites.add(SiteDomain.create(name, ownerId, DomainName.parseAll(List.of(domains)), true,
                List.of(proxy("/", web)), externalRef));
    }

    private List<String> siteNames(String q) {
        return siteNames(q, null);
    }

    private List<String> siteNames(String q, Long ownerId) {
        return sites.search(keyword(q), ownerId, 10).stream().map(SiteSearchHit::getName).toList();
    }

    private List<String> upstreamNames(String q) {
        return upstreamNames(q, 10);
    }

    private List<String> upstreamNames(String q, int limit) {
        return upstreams.search(keyword(q), limit).stream().map(UpstreamSearchHit::getName).toList();
    }

    private List<String> userNames(String q) {
        return users.search(keyword(q), 10).stream().map(UserDomain::getName).toList();
    }
}
