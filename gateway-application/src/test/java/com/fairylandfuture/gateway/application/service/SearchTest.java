package com.fairylandfuture.gateway.application.service;

import com.fairylandfuture.gateway.application.contract.result.search.SearchResult;
import com.fairylandfuture.gateway.application.contract.result.search.SearchResult.Group;
import com.fairylandfuture.gateway.application.contract.result.search.SearchResult.SiteHit;
import com.fairylandfuture.gateway.application.contract.result.search.SearchResult.UpstreamHit;
import com.fairylandfuture.gateway.application.contract.result.user.UserResult;
import com.fairylandfuture.gateway.application.contract.shared.CurrentUser;
import com.fairylandfuture.gateway.application.testkit.GatewayFixture;
import com.fairylandfuture.gateway.common.enums.ErrorCode;
import com.fairylandfuture.gateway.common.enums.UserRole;
import com.fairylandfuture.gateway.common.exception.DomainException.Type;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static com.fairylandfuture.gateway.application.testkit.Commands.proxy;
import static com.fairylandfuture.gateway.application.testkit.Commands.site;
import static com.fairylandfuture.gateway.application.testkit.DomainAssertions.assertRejected;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * 全局搜索里由应用层决定的部分:谁能搜到什么、关键字的整理和校验、每个类别返回多少。
 * 哪些内容算匹配、怎样排序由查询语句决定,在 gateway-infrastructure 测试。
 */
class SearchTest {

    private final GatewayFixture gateway = new GatewayFixture();

    private CurrentUser alice;

    private static List<String> names(Group<UpstreamHit> upstreams) {
        return upstreams.getItems().stream().map(UpstreamHit::getName).toList();
    }

    @BeforeEach
    void createSitesOfThreeOwners() {
        gateway.createUpstream("web", "web:80");
        alice = gateway.createUser("alice");
        CurrentUser bob = gateway.createUser("bob");
        gateway.siteService.create(alice, site("alice.example.com", proxy("/", "web")).build());
        gateway.siteService.create(bob, site("bob.example.com", proxy("/", "web")).build());
        gateway.createSite("admin.example.com", "/", "web");
    }

    private SearchResult search(CurrentUser caller, String q) {
        return gateway.searchService.search(caller, q, 5);
    }

    /**
     * 普通用户搜不到别人的站点和域名,也没有用户这一类。后端所有人都能查看。
     */
    @ParameterizedTest
    @ValueSource(strings = {"example", "bob", "admin", "alice", "web", "测试站点"})
    void usersOnlySearchTheirOwnSites(String q) {
        SearchResult found = search(alice, q);

        assertThat(found.getSites().getItems()).allSatisfy(hit -> {
            assertThat(hit.getOwner()).isEqualTo("alice");
            assertThat(hit.getId()).isEqualTo(1);
        });
        assertThat(found.getUsers()).as("没有用户这一类,不是空的列表").isNull();
    }

    @Test
    void usersFindTheirOwnSitesAndEveryUpstream() {
        assertThat(search(alice, "example").getSites().getItems()).singleElement()
                .satisfies(hit -> assertThat(hit.getMatchedDomain()).isEqualTo("alice.example.com"));
        assertThat(search(alice, "example").getSites().isHasMore()).isFalse();
        assertThat(search(alice, "web").getUpstreams().getItems()).singleElement().satisfies(hit -> {
            assertThat(hit.getName()).isEqualTo("web");
            assertThat(hit.getTargets()).containsExactly("web:80");
        });
        SearchResult nothing = search(alice, "bob");
        assertThat(nothing.getSites().getItems()).isEmpty();
        assertThat(nothing.getUpstreams().getItems()).isEmpty();
    }

    @Test
    void adminsSearchEverySiteAndUsers() {
        SearchResult found = search(gateway.admin, "bob");

        assertThat(found.getSites().getItems()).singleElement().satisfies(hit -> {
            assertThat(hit.getOwner()).isEqualTo("bob");
            assertThat(hit.getMatchedDomain()).isEqualTo("bob.example.com");
        });
        assertThat(found.getUsers().getItems()).extracting(UserResult::getName).containsExactly("bob");
        assertThat(search(gateway.admin, "example").getSites().getItems()).extracting(SiteHit::getMatchedDomain)
                .containsExactlyInAnyOrder("alice.example.com", "bob.example.com", "admin.example.com");
    }

    @Test
    void returnsWhatTheRepositoriesFound() {
        gateway.createUpstream("orders", "orders-a:8080", "orders-b:9090");
        gateway.createSite(site("www.shop.example.com", proxy("/", "orders")).name("Shop Front")
                .externalRef("order-1")
                .domains(List.of("www.shop.example.com", "other.example.org", "api.shop.example.com")).build());
        gateway.userService.update(alice.getUserId(), UserRole.USER, false);
        gateway.audit.clear();
        int loads = gateway.proxy.loads();
        int transactions = gateway.transaction.begun();

        SearchResult shop = search(gateway.admin, "shop");
        SearchResult port = search(gateway.admin, ":9090");
        SearchResult user = search(gateway.admin, "alice");

        assertThat(shop.getSites().getItems()).singleElement().satisfies(hit -> {
            assertThat(hit.getId()).isEqualTo(4);
            assertThat(hit.getName()).isEqualTo("Shop Front");
            assertThat(hit.getOwner()).isEqualTo("admin");
            assertThat(hit.getExternalRef()).isEqualTo("order-1");
            assertThat(hit.getDomainCount()).isEqualTo(3);
            assertThat(hit.getMatchedDomain()).isEqualTo("www.shop.example.com");
            assertThat(hit.getMatchedDomainCount()).isEqualTo(2);
        });
        assertThat(port.getUpstreams().getItems()).singleElement().satisfies(hit -> {
            assertThat(hit.getId()).isEqualTo(2);
            assertThat(hit.getName()).isEqualTo("orders");
            assertThat(hit.getTargets()).as("全部地址,不只是匹配的").containsExactly("orders-a:8080", "orders-b:9090");
            assertThat(hit.getMatchedTarget()).isEqualTo("orders-b:9090");
        });
        assertThat(user.getUsers().getItems()).singleElement().satisfies(hit -> {
            assertThat(hit.getId()).isEqualTo(alice.getUserId());
            assertThat(hit.getName()).isEqualTo("alice");
            assertThat(hit.getRole()).isEqualTo(UserRole.USER);
            assertThat(hit.isEnabled()).as("停用的用户也能搜到").isFalse();
        });
        assertThat(gateway.proxy.loads()).as("只查询,不下发配置").isEqualTo(loads);
        assertThat(gateway.transaction.begun()).as("不经过 ConfigPublisher,不排队").isEqualTo(transactions);
        assertThat(gateway.audit.notes()).isEmpty();
    }

    @Test
    void limitsEachGroup() {
        for (int i = 1; i <= 22; i++) {
            gateway.createUpstream("svc-%02d".formatted(i), "svc-%02d:80".formatted(i));
        }
        gateway.createSite("svc.example.com", "/", "svc-01");

        SearchResult two = gateway.searchService.search(gateway.admin, "svc", 2);

        assertThat(names(two.getUpstreams())).containsExactly("svc-01", "svc-02");
        assertThat(two.getUpstreams().isHasMore()).isTrue();
        assertThat(two.getSites().getItems()).as("每个类别各算各的").hasSize(1);
        assertThat(two.getSites().isHasMore()).isFalse();
        assertThat(two.getUsers().getItems()).isEmpty();
        assertThat(two.getUsers().isHasMore()).isFalse();

        assertThat(names(gateway.searchService.search(gateway.admin, "svc", 0).getUpstreams())).as("小于 1 时按 1")
                .containsExactly("svc-01");
        assertThat(names(gateway.searchService.search(gateway.admin, "svc", -7).getUpstreams())).hasSize(1);
        Group<UpstreamHit> capped = gateway.searchService.search(gateway.admin, "svc", 100).getUpstreams();
        assertThat(capped.getItems()).as("大于 20 时按 20").hasSize(20);
        assertThat(capped.isHasMore()).isTrue();
    }

    @Test
    void hasMoreOnlyWhenSomethingIsLeftOut() {
        for (int i = 1; i <= 3; i++) {
            gateway.createUpstream("svc-" + i, "svc-" + i + ":80");
        }

        assertThat(gateway.searchService.search(gateway.admin, "svc", 2).getUpstreams().isHasMore()).isTrue();
        Group<UpstreamHit> all = gateway.searchService.search(gateway.admin, "svc", 3).getUpstreams();
        assertThat(all.getItems()).hasSize(3);
        assertThat(all.isHasMore()).as("刚好全部返回").isFalse();
        assertThat(gateway.searchService.search(gateway.admin, "svc", 4).getUpstreams().isHasMore()).isFalse();
    }

    @Test
    void ignoresCaseAndSurroundingSpaces() {
        gateway.createSite(site("promo.example.com", proxy("/", "web")).name("100%_Off").build());

        assertThat(search(gateway.admin, " PROMO.Example ").getSites().getItems()).extracting(SiteHit::getName)
                .containsExactly("100%_Off");
        assertThat(search(gateway.admin, "\t100%_OFF\n").getSites().getItems()).extracting(SiteHit::getName)
                .containsExactly("100%_Off");
        assertThat(search(gateway.admin, " ALICE ").getUsers().getItems()).extracting(UserResult::getName)
                .containsExactly("alice");
        assertThat(names(search(gateway.admin, " WEB:80 ").getUpstreams())).containsExactly("web");
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "  ", "\t\n"})
    void rejectsEmptyKeyword(String q) {
        assertRejected(() -> search(gateway.admin, q), Type.INVALID, ErrorCode.VALIDATION_FAILED)
                .withMessage("搜索的内容不能为空");
        assertRejected(() -> search(alice, q), Type.INVALID, ErrorCode.VALIDATION_FAILED);
    }

    @Test
    void rejectsKeywordLongerThanADomain() {
        assertRejected(() -> search(gateway.admin, "a".repeat(254)), Type.INVALID, ErrorCode.VALIDATION_FAILED)
                .withMessage("搜索的内容最长 253 个字符");

        assertThat(search(gateway.admin, "a".repeat(253)).getSites().getItems()).isEmpty();
        assertThat(search(gateway.admin, "  " + "a".repeat(253) + "  ").getSites().getItems())
                .as("去掉首尾空格之后才算长度").isEmpty();
    }
}
