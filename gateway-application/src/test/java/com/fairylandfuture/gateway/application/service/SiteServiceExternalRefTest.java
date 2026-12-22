package com.fairylandfuture.gateway.application.service;

import com.fairylandfuture.gateway.application.contract.command.SiteCommand;
import com.fairylandfuture.gateway.application.contract.result.site.SiteResult;
import com.fairylandfuture.gateway.application.contract.shared.CurrentUser;
import com.fairylandfuture.gateway.application.testkit.GatewayFixture;
import com.fairylandfuture.gateway.common.enums.ErrorCode;
import com.fairylandfuture.gateway.common.exception.DomainException.Type;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static com.fairylandfuture.gateway.application.testkit.Commands.site;
import static com.fairylandfuture.gateway.application.testkit.Commands.staticFiles;
import static com.fairylandfuture.gateway.application.testkit.DomainAssertions.assertRejected;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * 站点的外部标识:调用方自己的编号,用来在没有收到响应时找回已经创建的站点。站点 1 是 alice 的,没有标识。
 */
class SiteServiceExternalRefTest {

    private final GatewayFixture gateway = new GatewayFixture();
    private CurrentUser alice;
    private CurrentUser bob;

    private static SiteCommand.SiteCommandBuilder staticSite(String domain) {
        return site(domain, staticFiles("/aaaa")).name("站点");
    }

    private static List<Long> ids(List<SiteResult> sites) {
        return sites.stream().map(SiteResult::getId).toList();
    }

    @BeforeEach
    void createUsers() {
        alice = gateway.createUser("alice");
        bob = gateway.createUser("bob");
        gateway.siteService.create(alice, staticSite("a.example.com").build());
    }

    @Test
    void findsSiteByExternalRef() {
        SiteCommand command = staticSite("b.example.com").externalRef("order-1").build();
        assertThat(gateway.siteService.create(alice, command).getExternalRef()).isEqualTo("order-1");
        int requests = gateway.proxy.requests.get();

        // 重复提交同一个请求:先检查标识,得到已有站点的编号,而不是域名冲突
        assertRejected(() -> gateway.siteService.create(alice, command), Type.CONFLICT, ErrorCode.EXTERNAL_REF_CONFLICT)
                .satisfies(e -> assertThat(e.getDetails())
                        .isEqualTo(Map.of("siteId", 2L, "externalRef", "order-1")));
        assertThat(gateway.proxy.requests.get()).isEqualTo(requests);
        assertThat(gateway.siteService.create(bob, staticSite("c.example.com").externalRef("order-1").build()).getId())
                .as("不同用户可以使用相同的标识").isEqualTo(3);

        assertThat(ids(gateway.siteService.list(alice, "order-1"))).containsExactly(2L);
        assertThat(ids(gateway.siteService.list(gateway.admin, "order-1"))).as("管理员看到全部用户的")
                .containsExactly(2L, 3L);
        assertThat(gateway.siteService.list(alice, "none")).isEmpty();
        assertThat(ids(gateway.siteService.list(alice, null))).as("不传时不按标识过滤").containsExactly(1L, 2L);
    }

    /**
     * 标识在所有者名下不能重复,与谁来操作无关。
     */
    @Test
    void refIsUniquePerOwnerNotPerCaller() {
        gateway.siteService.create(alice, staticSite("b.example.com").externalRef("order-1").build());

        assertRejected(() -> gateway.createSite(staticSite("c.example.com").owner("alice").externalRef("order-1").build()),
                Type.CONFLICT, ErrorCode.EXTERNAL_REF_CONFLICT);
        assertThat(gateway.createSite(staticSite("c.example.com").externalRef("order-1").build()).getOwner())
                .isEqualTo("admin");
        // 转交给已经用了这个标识的人
        assertRejected(() -> gateway.siteService.update(gateway.admin, 3,
                        staticSite("c.example.com").owner("alice").build()),
                Type.CONFLICT, ErrorCode.EXTERNAL_REF_CONFLICT)
                .satisfies(e -> assertThat(e.getDetails()).containsEntry("siteId", 2L));
        assertThat(gateway.siteService.get(3).getOwner()).isEqualTo("admin");
    }

    @Test
    void updateKeepsExternalRefUnlessGiven() {
        gateway.siteService.update(alice, 1, staticSite("a.example.com").externalRef("order-1").build());

        assertThat(gateway.siteService.update(alice, 1, staticSite("a.example.com").build()).getExternalRef())
                .as("没有传表示不变").isEqualTo("order-1");
        assertThat(gateway.siteService.update(alice, 1, staticSite("a.example.com").externalRef("order-1").build())
                .getExternalRef()).as("自己的标识不算重复").isEqualTo("order-1");
        assertThat(gateway.siteService.update(alice, 1, staticSite("a.example.com").externalRef("").build())
                .getExternalRef()).as("空字符串表示取消").isNull();
        assertThat(gateway.siteService.get(1).getExternalRef()).isNull();
    }

    @Test
    void updateCannotTakeTheRefOfAnotherSite() {
        gateway.siteService.create(alice, staticSite("b.example.com").externalRef("order-2").build());

        assertRejected(() -> gateway.siteService.update(alice, 1,
                        staticSite("a.example.com").externalRef("order-2").build()),
                Type.CONFLICT, ErrorCode.EXTERNAL_REF_CONFLICT)
                .satisfies(e -> assertThat(e.getDetails())
                        .isEqualTo(Map.of("siteId", 2L, "externalRef", "order-2")));

        assertThat(gateway.siteService.get(1).getExternalRef()).isNull();
    }

    @Test
    void blankRefMeansNone() {
        SiteResult first = gateway.siteService.create(alice, staticSite("b.example.com").externalRef("  ").build());
        SiteResult second = gateway.siteService.create(alice, staticSite("c.example.com").externalRef("").build());
        SiteResult padded = gateway.siteService.create(alice, staticSite("d.example.com").externalRef(" order-3 ").build());

        assertThat(first.getExternalRef()).isNull();
        assertThat(second.getExternalRef()).as("没有标识的站点可以有多个").isNull();
        assertThat(padded.getExternalRef()).isEqualTo("order-3");
    }
}
