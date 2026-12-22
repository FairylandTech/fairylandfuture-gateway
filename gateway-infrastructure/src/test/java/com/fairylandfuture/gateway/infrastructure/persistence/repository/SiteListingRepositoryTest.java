package com.fairylandfuture.gateway.infrastructure.persistence.repository;

import com.fairylandfuture.gateway.common.enums.PluginMode;
import com.fairylandfuture.gateway.common.enums.SiteRuleType;
import com.fairylandfuture.gateway.domain.model.plugin.PluginConfigDomain;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.PluginTarget;
import com.fairylandfuture.gateway.domain.model.site.SiteDomain;
import com.fairylandfuture.gateway.domain.model.site.valueobject.DomainName;
import com.fairylandfuture.gateway.domain.model.site.valueobject.RulePath;
import com.fairylandfuture.gateway.domain.model.site.valueobject.SiteRule;
import com.fairylandfuture.gateway.infrastructure.InfrastructureTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

/**
 * 普通用户的站点列表只读取自己的站点,用的是另外几条查询,读出的内容要与逐个读取的相同。
 * 还有判断所有者、按外部标识查找这两条按用户区分的查询。谁能看到哪些站点由应用层和接口层决定。
 */
class SiteListingRepositoryTest extends InfrastructureTest {

    private long web;
    private long alice;
    private long bob;

    @BeforeEach
    void createUsers() {
        web = upstream("web", "web:80");
        alice = user("alice");
        bob = user("bob");
    }

    @Test
    void findsOnlySitesOfTheOwner() {
        long first = site("alice 的", alice, List.of("alice.example.com"), proxy("/", web));
        long other = site("bob 的", bob, List.of("bob.example.com"), proxy("/", web));
        long admin = site("admin.example.com", "/", web);
        long second = site("alice 的另一个", alice, List.of("www.alice.example.com"), staticFiles("/"));

        assertThat(sites.findByOwner(alice)).as("按编号排序")
                .extracting(SiteDomain::getId, SiteDomain::getOwnerName, site -> site.getDomains().toString())
                .containsExactly(tuple(first, "alice", "[alice.example.com]"),
                        tuple(second, "alice", "[www.alice.example.com]"));
        assertThat(sites.findByOwner(bob)).extracting(SiteDomain::getId).containsExactly(other);
        assertThat(sites.findByOwner(ADMIN)).extracting(SiteDomain::getId).containsExactly(admin);
        assertThat(sites.findByOwner(user("carol"))).as("没有站点的用户").isEmpty();
        assertThat(sites.findAll()).as("不按所有者读取时是全部")
                .extracting(SiteDomain::getId).containsExactly(first, other, admin, second);
    }

    @Test
    void ownerListEqualsReadingEachSite() {
        site("bob 的", bob, List.of("bob.example.com"), proxy("/", web), staticFiles("/files/"));
        long full = sites.add(SiteDomain.create("完整", alice,
                DomainName.parseAll(List.of("a2.example.com", "a1.example.com")), false,
                List.of(SiteRule.staticFiles(RulePath.parse("/"), true),
                        SiteRule.proxy(RulePath.parse("/api/"), web, null, true).withReadTimeout(90)), "order-1"));
        long plain = site("简单", alice, List.of("a3.example.com"), proxy("/", web));
        jdbc.sql("update sites set current_release = 3 where id = ?").param(full).update();

        List<SiteDomain> listed = sites.findByOwner(alice);

        assertThat(listed).usingRecursiveFieldByFieldElementComparator()
                .containsExactly(sites.findById(full).orElseThrow(), sites.findById(plain).orElseThrow());
        assertThat(sites.findAll().stream().filter(site -> site.isOwnedBy(alice)))
                .as("与管理员读取全部站点时的内容也相同")
                .usingRecursiveFieldByFieldElementComparator().containsExactlyElementsOf(listed);

        // 几种读法都漏掉同一项时上面发现不了,所以再核对一遍内容
        SiteDomain site = listed.getFirst();
        assertThat(site).extracting(SiteDomain::getId, SiteDomain::getName, SiteDomain::getOwnerId,
                        SiteDomain::getOwnerName, SiteDomain::isForceHttps, SiteDomain::getCurrentRelease,
                        SiteDomain::getExternalRef, SiteDomain::isEnabled)
                .containsExactly(full, "完整", alice, "alice", false, 3, "order-1", true);
        assertThat(site.getDomains()).as("绑定的顺序,不是字母顺序")
                .extracting(DomainName::getValue).containsExactly("a2.example.com", "a1.example.com");
        assertThat(site.getRules()).extracting(rule -> rule.getPath().getValue(), SiteRule::getType,
                        SiteRule::getUpstreamId, SiteRule::getUpstreamName, SiteRule::isWebsocket,
                        SiteRule::isSpaFallback, SiteRule::getReadTimeout, SiteRule::isStripPrefix)
                .containsExactly(tuple("/", SiteRuleType.STATIC, null, null, false, true, null, true),
                        tuple("/api/", SiteRuleType.PROXY, web, "web", true, false, 90, false));
        assertThat(site.getRules()).extracting(SiteRule::getId).doesNotContainNull().doesNotHaveDuplicates();
        assertThat(site.getCreatedAt()).isNotNull();
        assertThat(listed.getLast()).extracting(SiteDomain::isForceHttps, SiteDomain::getCurrentRelease,
                SiteDomain::getExternalRef).containsExactly(true, null, null);
    }

    /**
     * 站点列表里的访问控制等设置也只读取自己站点的,不包括全局的。
     */
    @Test
    void pluginsOfOwnerEqualThoseOfTheirSites() {
        long first = site("第一个", alice, List.of("a1.example.com"), staticFiles("/"), proxy("/api/", web));
        long second = site("第二个", alice, List.of("a2.example.com"), proxy("/", web));
        long other = site("bob 的", bob, List.of("b1.example.com"), proxy("/", web));
        long api = sites.findById(first).orElseThrow().getRules().getLast().getId();
        plugin(PluginTarget.global(), "ip-restriction", Map.of("deny", List.of("198.51.100.1")));
        plugin(PluginTarget.site(first), "ip-restriction",
                Map.of("allow", List.of("203.0.113.0/24"), "deny", List.of("203.0.113.9")));
        plugin(PluginTarget.site(other), "ip-restriction", Map.of("deny", List.of("192.0.2.1")));
        plugin(PluginTarget.rule(first, api), "key-auth", Map.of());
        plugin(PluginTarget.rule(first, api), "rate-limiting", Map.of("second", 10, "minute", 100));
        plugins.save(PluginConfigDomain.builder().pluginName("ip-restriction").target(PluginTarget.site(second))
                .mode(PluginMode.DISABLED).build());

        List<PluginConfigDomain> listed = plugins.findByOwner(alice);

        List<PluginConfigDomain> each = new ArrayList<>(plugins.findBySite(first));
        each.addAll(plugins.findBySite(second));
        assertThat(listed).usingRecursiveFieldByFieldElementComparator().containsExactlyInAnyOrderElementsOf(each);
        assertThat(listed).as("按保存的先后")
                .extracting(PluginConfigDomain::getTarget, PluginConfigDomain::getPluginName, PluginConfigDomain::getMode)
                .containsExactly(tuple(PluginTarget.site(first), "ip-restriction", PluginMode.OVERRIDE),
                        tuple(PluginTarget.rule(first, api), "key-auth", PluginMode.OVERRIDE),
                        tuple(PluginTarget.rule(first, api), "rate-limiting", PluginMode.OVERRIDE),
                        tuple(PluginTarget.site(second), "ip-restriction", PluginMode.DISABLED));
        assertThat(listed.getFirst().getConfig().toMap()).isEqualTo(
                Map.of("allow", List.of("203.0.113.0/24"), "deny", List.of("203.0.113.9")));
        assertThat(plugins.findByOwner(bob)).extracting(PluginConfigDomain::getTarget)
                .containsExactly(PluginTarget.site(other));
        assertThat(plugins.findByOwner(ADMIN)).as("全局的设置不属于任何人").isEmpty();
        assertThat(plugins.findAll()).hasSize(6);
    }

    /**
     * 别人的站点和不存在的站点结果相同,接口层因此给出同样的 404。
     */
    @Test
    void isOwnerOnlyForTheOwnSite() {
        long id = site("alice 的", alice, List.of("a.example.com"), proxy("/", web));

        assertThat(sites.isOwner(id, alice)).isTrue();
        assertThat(sites.isOwner(id, bob)).isFalse();
        assertThat(sites.isOwner(id, ADMIN)).as("管理员不是所有者,他能访问是接口层按角色放行的").isFalse();
        assertThat(sites.isOwner(id + 1, alice)).as("不存在的站点").isFalse();
    }

    @Test
    void transferredSiteIsListedForTheNewOwner() {
        long id = site("站点", alice, List.of("a.example.com"), proxy("/", web));
        long kept = site("留下的", alice, List.of("b.example.com"), proxy("/", web));

        SiteDomain site = sites.findById(id).orElseThrow();
        site.modify(site.getName(), bob, site.getDomains(), site.isForceHttps(), site.getRules(),
                site.getExternalRef());
        transaction.executeWithoutResult(status -> sites.update(site));

        assertThat(sites.findByOwner(alice)).extracting(SiteDomain::getId).containsExactly(kept);
        assertThat(sites.findByOwner(bob)).extracting(SiteDomain::getId, SiteDomain::getOwnerName)
                .containsExactly(tuple(id, "bob"));
        assertThat(sites.isOwner(id, alice)).isFalse();
        assertThat(sites.isOwner(id, bob)).isTrue();
        assertThat(sites.count(alice)).isOne();
        assertThat(sites.count(bob)).isOne();
    }

    @Test
    void findsSiteByExternalRefOfTheOwnerOnly() {
        long first = addSite(alice, "order-1", "a1.example.com");
        long same = addSite(bob, "order-1", "b1.example.com");
        long none = addSite(alice, null, "a2.example.com");

        assertThat(sites.findIdByExternalRef(alice, "order-1")).contains(first);
        assertThat(sites.findIdByExternalRef(bob, "order-1")).as("不同的用户可以用同一个标识").contains(same);
        assertThat(sites.findIdByExternalRef(ADMIN, "order-1")).isEmpty();
        assertThat(sites.findIdByExternalRef(alice, "order-2")).isEmpty();
        // 列表按标识筛选是应用层做的,用的是这里读出的值
        assertThat(sites.findByOwner(alice)).extracting(SiteDomain::getId, SiteDomain::getExternalRef)
                .containsExactly(tuple(first, "order-1"), tuple(none, null));
    }

    /**
     * 应用层保存前先按标识查找,这里是最后一道:查找只会得到一个站点。
     */
    @Test
    void externalRefIsUniquePerOwner() {
        addSite(alice, "order-1", "a1.example.com");

        assertThatThrownBy(() -> addSite(alice, "order-1", "a2.example.com"))
                .isInstanceOf(DuplicateKeyException.class);
        assertThat(count("sites")).as("没有留下站点和域名").isOne();
        assertThat(count("site_domains")).isOne();

        addSite(alice, null, "a3.example.com");
        addSite(alice, null, "a4.example.com");
        assertThat(sites.findByOwner(alice)).as("没有标识的站点不受限制").hasSize(3);
    }

    private long addSite(long ownerId, String externalRef, String domain) {
        return sites.add(SiteDomain.create("站点", ownerId, DomainName.parseAll(List.of(domain)), true,
                List.of(proxy("/", web)), externalRef));
    }
}
