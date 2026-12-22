package com.fairylandfuture.gateway.application.service;

import com.fairylandfuture.gateway.application.contract.result.site.SiteResult;
import com.fairylandfuture.gateway.application.contract.shared.CurrentUser;
import com.fairylandfuture.gateway.application.testkit.GatewayFixture;
import com.fairylandfuture.gateway.common.enums.ErrorCode;
import com.fairylandfuture.gateway.common.exception.DomainException.Type;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.fairylandfuture.gateway.application.testkit.Commands.proxy;
import static com.fairylandfuture.gateway.application.testkit.Commands.rateLimit;
import static com.fairylandfuture.gateway.application.testkit.Commands.site;
import static com.fairylandfuture.gateway.application.testkit.Commands.staticFiles;
import static com.fairylandfuture.gateway.application.testkit.DomainAssertions.assertRejected;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * 站点的所有者:谁能看到、谁能转交。按编号访问单个站点时,由接口层用 isOwner 拦截(gateway-interfaces 的 EndpointAccessTest)。
 */
class SiteOwnershipTest {

    private final GatewayFixture gateway = new GatewayFixture();
    private CurrentUser alice;
    private CurrentUser bob;

    private static List<Long> ids(List<SiteResult> sites) {
        return sites.stream().map(SiteResult::getId).toList();
    }

    @BeforeEach
    void createUsers() {
        gateway.createUpstream("web", "web:80");
        alice = gateway.createUser("alice");
        bob = gateway.createUser("bob");
    }

    private SiteResult create(CurrentUser caller, String domain) {
        return gateway.siteService.create(caller, site(domain, proxy("/", "web")).build());
    }

    private SiteResult update(CurrentUser caller, String owner) {
        return gateway.siteService.update(caller, 1, site("a.example.com", proxy("/", "web")).owner(owner).build());
    }

    @Test
    void usersOnlySeeTheirOwnSites() {
        assertThat(create(alice, "alice.example.com").getOwner()).as("默认属于创建它的人").isEqualTo("alice");
        create(bob, "bob.example.com");
        create(gateway.admin, "admin.example.com");

        assertThat(ids(gateway.siteService.list(alice, null))).containsExactly(1L);
        assertThat(ids(gateway.siteService.list(bob, null))).containsExactly(2L);
        assertThat(ids(gateway.siteService.list(gateway.admin, null))).containsExactly(1L, 2L, 3L);
        assertThat(gateway.siteService.isOwner(1, alice)).isTrue();
        assertThat(gateway.siteService.isOwner(1, bob)).isFalse();
        assertThat(gateway.siteService.isOwner(9, bob)).as("与别人的站点没有区别").isFalse();
    }

    /**
     * 普通用户的列表只读取自己的站点,是另外的查询,内容要与逐个查看的完全相同。
     */
    @Test
    void usersListTheSameContentAsDetails() {
        create(bob, "bob.example.com");
        gateway.siteService.create(alice, site("a2.example.com", staticFiles("/").spaFallback(true),
                proxy("/api/", "web").requireKey(true).readTimeout(90).rateLimit(rateLimit(10, 100, null)))
                .name("完整").domains(List.of("a2.example.com", "a1.example.com")).externalRef("order-1")
                .ipAllow(List.of("203.0.113.0/24")).ipDeny(List.of("203.0.113.9")).build());
        create(alice, "a3.example.com");

        List<SiteResult> listed = gateway.siteService.list(alice, null);

        assertThat(listed).usingRecursiveComparison()
                .isEqualTo(List.of(gateway.siteService.get(2), gateway.siteService.get(3)));
        assertThat(listed.getFirst()).satisfies(full -> {
            assertThat(full.getDomains()).as("按提交的顺序").containsExactly("a2.example.com", "a1.example.com");
            assertThat(full.getIpAllow()).containsExactly("203.0.113.0/24");
            assertThat(full.getIpDeny()).containsExactly("203.0.113.9");
            assertThat(full.getRules().getFirst().getSpaFallback()).isTrue();
            assertThat(full.getRules().getLast().getRequireKey()).isTrue();
            assertThat(full.getRules().getLast().getReadTimeout()).isEqualTo(90);
            assertThat(full.getRules().getLast().getRateLimit().getMinute()).isEqualTo(100);
        });
        assertThat(ids(gateway.siteService.list(alice, "order-1"))).containsExactly(2L);
        assertThat(gateway.siteService.list(bob, "order-1")).as("别人的标识查不到").isEmpty();
    }

    @Test
    void ownerStaysWhenNotGiven() {
        create(alice, "a.example.com");

        assertThat(update(alice, null).getOwner()).isEqualTo("alice");
        assertThat(update(gateway.admin, null).getOwner()).as("管理员修改时不指定,归属不变").isEqualTo("alice");
        assertRejected(() -> create(bob, "a.example.com"), Type.CONFLICT, ErrorCode.DOMAIN_CONFLICT)
                .as("别人不能抢走已经绑定的域名");
    }

    @Test
    void onlyAdminsTransferSites() {
        create(alice, "a.example.com");
        int requests = gateway.proxy.requests.get();

        assertRejected(() -> update(alice, "bob"), Type.FORBIDDEN, ErrorCode.FORBIDDEN)
                .withMessage("只有管理员可以把站点交给其他用户");
        assertRejected(() -> gateway.siteService.create(alice,
                site("c.example.com", proxy("/", "web")).owner("bob").build()), Type.FORBIDDEN, ErrorCode.FORBIDDEN);
        assertRejected(() -> update(alice, "nobody"), Type.FORBIDDEN, ErrorCode.FORBIDDEN)
                .as("不告诉普通用户某个用户名存不存在");
        assertThat(gateway.proxy.requests).hasValue(requests);
        assertThat(gateway.database.sites.size()).isOne();
        assertThat(update(alice, "alice").getOwner()).as("指定自己可以").isEqualTo("alice");

        assertThat(update(gateway.admin, "bob").getOwner()).isEqualTo("bob");
        assertThat(gateway.siteService.isOwner(1, alice)).isFalse();
        assertThat(gateway.siteService.isOwner(1, bob)).isTrue();
        assertThat(gateway.siteService.list(alice, null)).isEmpty();
        assertRejected(() -> update(gateway.admin, "nobody"), Type.INVALID, ErrorCode.VALIDATION_FAILED)
                .withMessage("用户不存在:nobody");
        assertThat(gateway.siteService.get(1).getOwner()).isEqualTo("bob");
    }

    @Test
    void adminsCreateSitesForOthers() {
        SiteResult created = gateway.createSite(site("a.example.com", proxy("/", "web")).owner("alice").build());

        assertThat(created.getOwner()).isEqualTo("alice");
        assertThat(ids(gateway.siteService.list(alice, null))).containsExactly(1L);
    }
}
