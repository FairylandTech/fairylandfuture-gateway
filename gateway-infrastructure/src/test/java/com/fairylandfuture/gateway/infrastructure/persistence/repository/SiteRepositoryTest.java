package com.fairylandfuture.gateway.infrastructure.persistence.repository;

import com.fairylandfuture.gateway.common.enums.SiteRuleType;
import com.fairylandfuture.gateway.domain.model.site.SiteDomain;
import com.fairylandfuture.gateway.domain.model.site.valueobject.DomainName;
import com.fairylandfuture.gateway.domain.model.site.valueobject.RulePath;
import com.fairylandfuture.gateway.domain.model.site.valueobject.SiteRule;
import com.fairylandfuture.gateway.domain.port.DeferredConstraints;
import com.fairylandfuture.gateway.infrastructure.InfrastructureTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 站点的域名和规则怎样写进表里。一次修改由应用层放在一个事务里,这里用 transaction 模拟。
 */
class SiteRepositoryTest extends InfrastructureTest {

    @Autowired
    private DeferredConstraints constraints;

    private long web;

    private static List<DomainName> names(String... values) {
        return DomainName.parseAll(List.of(values));
    }

    @BeforeEach
    void createUpstream() {
        web = upstream("web", "web:80");
    }

    // ---------- 域名 ----------

    @Test
    void addedDomainsGoAfterExistingOnes() {
        long id = site("站点", ADMIN, List.of("c.example.com", "b.example.com"), proxy("/", web));

        sites.addDomains(id, names("z.example.com", "a.example.com"));
        sites.removeDomain(id, DomainName.parse("b.example.com"));
        sites.addDomains(id, names("d.example.com"));

        assertThat(domains(id)).containsExactly("c.example.com", "z.example.com", "a.example.com", "d.example.com");
    }

    @Test
    void removesDomainOnlyFromItsOwnSite() {
        long first = site("a.example.com", "/", web);
        long second = site("b.example.com", "/", web);

        sites.removeDomain(first, DomainName.parse("b.example.com"));

        assertThat(domains(second)).containsExactly("b.example.com");
        assertThat(domains(first)).containsExactly("a.example.com");
    }

    @Test
    void updateSavesDomainsInTheSubmittedOrder() {
        long id = site("站点", ADMIN, List.of("a.example.com", "b.example.com", "c.example.com"), proxy("/", web));
        long before = domainId("c.example.com");

        update(id, names("c.example.com", "new.example.com", "a.example.com"), find(id).getRules());

        assertThat(domains(id)).containsExactly("c.example.com", "new.example.com", "a.example.com");
        assertThat(domainId("c.example.com")).as("保留的域名不删掉重建").isEqualTo(before);
    }

    @Test
    void movesDomainsToTheEndOfTheTargetSite() {
        long from = site("来源", ADMIN, List.of("a.example.com", "b.example.com", "c.example.com"), proxy("/", web));
        long to = site("目标", ADMIN, List.of("d.example.com"), proxy("/", web));
        long third = site("e.example.com", "/", web);

        sites.moveDomains(names("c.example.com", "a.example.com", "e.example.com"), from, to);

        assertThat(domains(to)).containsExactly("d.example.com", "c.example.com", "a.example.com");
        assertThat(domains(from)).containsExactly("b.example.com");
        assertThat(domains(third)).as("不属于来源站点的不移动").containsExactly("e.example.com");
    }

    @Test
    void movedDomainsKeepTheirCertificates() {
        long from = site("a.example.com", "/", web);
        long to = site("b.example.com", "/", web);
        certificate("a.example.com", Instant.now().plusSeconds(86_400));

        sites.moveDomains(names("a.example.com"), from, to);

        assertThat(certificates.findChain("a.example.com", DIRECTORY)).isPresent();
    }

    @Test
    void changingDomainsUpdatesTheSiteTimestamp() {
        long from = site("a.example.com", "/", web);
        long to = site("b.example.com", "/", web);

        makeOld();
        sites.addDomains(from, names("c.example.com"));
        assertThat(recentlyUpdated()).containsExactly(from);

        makeOld();
        sites.removeDomain(from, DomainName.parse("c.example.com"));
        assertThat(recentlyUpdated()).containsExactly(from);

        makeOld();
        sites.moveDomains(names("a.example.com"), from, to);
        assertThat(recentlyUpdated()).containsExactly(from, to);
    }

    @Test
    void reportsWhichSiteUsesEachDomain() {
        long first = site("第一个", ADMIN, List.of("b.example.com", "a.example.com"), proxy("/", web));
        long second = site("第二个", ADMIN, List.of("c.example.com"), proxy("/", web));
        List<DomainName> asked = names("c.example.com", "b.example.com", "a.example.com", "free.example.com");

        assertThat(sites.findOccupied(asked, null)).containsExactly("a.example.com", "b.example.com", "c.example.com");
        assertThat(sites.findOccupied(asked, first)).containsExactly("c.example.com");
        assertThat(sites.findSiteIds(asked)).isEqualTo(Map.of(DomainName.parse("a.example.com"), first,
                DomainName.parse("b.example.com"), first, DomainName.parse("c.example.com"), second));
        assertThat(sites.findSiteIds(List.of())).isEmpty();
        assertThat(sites.findNameByDomain(DomainName.parse("c.example.com"))).contains("第二个");
        assertThat(sites.findNameByDomain(DomainName.parse("free.example.com"))).isEmpty();
    }

    @Test
    void domainIsUniqueInTheTable() {
        site("a.example.com", "/", web);
        long other = site("b.example.com", "/", web);

        assertThatThrownBy(() -> jdbc.sql(
                "insert into site_domains (domain, site_id, position) values ('a.example.com', ?, 1)")
                .param(other).update()).isInstanceOf(DuplicateKeyException.class);
    }

    // ---------- 规则 ----------

    /**
     * Kong 的服务名和插件设置都按规则的编号对应。
     */
    @Test
    void updateModifiesRulesInPlace() {
        long id = site("站点", ADMIN, List.of("a.example.com"), proxy("/a", web), proxy("/b", web), proxy("/c", web));
        List<SiteRule> saved = find(id).getRules();
        SiteRule a = saved.get(0);
        SiteRule b = saved.get(1);
        SiteRule c = saved.get(2);

        update(id, names("a.example.com"), List.of(c, a, b));
        assertThat(rules(id)).as("调整顺序").containsExactly(c.getId() + " /c", a.getId() + " /a", b.getId() + " /b");

        update(id, names("a.example.com"), List.of(proxy("/b2", web).withId(b.getId()), c));
        assertThat(rules(id)).as("带编号改路径,删除没有提交的规则")
                .containsExactly(b.getId() + " /b2", c.getId() + " /c");

        update(id, names("a.example.com"), List.of(c, proxy("/new", web)));
        assertThat(rules(id)).satisfiesExactly(
                kept -> assertThat(kept).isEqualTo(c.getId() + " /c"),
                added -> assertThat(Long.parseLong(added.split(" ")[0])).as("新规则得到新编号").isGreaterThan(c.getId()));
    }

    /**
     * 路径和顺序的唯一约束在提交时才检查,逐条修改的中间状态可以重复。
     */
    @Test
    void swapsPathsOfTwoRules() {
        long id = site("站点", ADMIN, List.of("a.example.com"), proxy("/a", web), proxy("/b", web));
        long first = find(id).getRules().get(0).getId();
        long second = find(id).getRules().get(1).getId();

        update(id, names("a.example.com"),
                List.of(proxy("/b", web).withId(first), proxy("/a", web).withId(second)));

        assertThat(rules(id)).containsExactly(first + " /b", second + " /a");
    }

    @Test
    void updateWithOnlyNewRulesRemovesAllOldOnes() {
        long id = site("站点", ADMIN, List.of("a.example.com"), proxy("/a", web), proxy("/b", web));
        long other = site("b.example.com", "/", web);

        update(id, names("a.example.com"), List.of(proxy("/a", web)));

        assertThat(rules(id)).singleElement().satisfies(rule -> assertThat(rule).endsWith(" /a"));
        assertThat(count("site_rules")).isEqualTo(2);
        assertThat(rules(other)).hasSize(1);
    }

    /**
     * 原地修改时,可以为空的列要写入 NULL,不能保留旧值。
     */
    @Test
    void updateClearsOptionalColumns() {
        SiteRule rule = SiteRule.proxy(RulePath.parse("/a"), web, null, true).withReadTimeout(360);
        long id = sites.add(SiteDomain.create("站点", ADMIN, names("a.example.com"), true, List.of(rule), "order-1"));
        long ruleId = find(id).getRules().getFirst().getId();

        update(id, names("a.example.com"), List.of(proxy("/a", web).withId(ruleId)));
        assertThat(find(id).getRules().getFirst().getReadTimeout()).isNull();
        assertThat(find(id).getRules().getFirst().isWebsocket()).isFalse();
        assertThat(find(id).getExternalRef()).isNull();

        update(id, names("a.example.com"), List.of(staticFiles("/a").withId(ruleId)));
        assertThat(jdbc.sql("""
                select concat_ws(',', type, coalesce(upstream_id::text, 'null'), coalesce(read_timeout::text, 'null'),
                                 strip_prefix) from site_rules where id = ?""")
                .param(ruleId).query(String.class).single()).isEqualTo("STATIC,null,null,t");
        assertThat(find(id).getRules().getFirst()).extracting(SiteRule::getType, SiteRule::getUpstreamId)
                .containsExactly(SiteRuleType.STATIC, null);
    }

    @Test
    void cannotModifyRuleOfAnotherSite() {
        long first = site("a.example.com", "/a", web);
        long second = site("b.example.com", "/b", web);
        long foreign = find(second).getRules().getFirst().getId();

        assertThatThrownBy(() -> update(first, names("a.example.com"), List.of(proxy("/stolen", web).withId(foreign))))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("不属于站点 " + first);

        assertThat(rules(first)).singleElement().satisfies(rule -> assertThat(rule).endsWith(" /a"));
        assertThat(rules(second)).containsExactly(foreign + " /b");
    }

    @Test
    void duplicatePathFailsWhenCommitting() {
        long id = site("a.example.com", "/a", web);
        List<SiteRule> duplicated = new ArrayList<>(find(id).getRules());
        duplicated.add(proxy("/a", web));
        AtomicBoolean saved = new AtomicBoolean();

        assertThatThrownBy(() -> transaction.executeWithoutResult(status -> {
            SiteDomain site = find(id);
            site.modify("站点", ADMIN, names("a.example.com"), true, duplicated, null);
            sites.update(site);
            saved.set(true);
        })).isInstanceOf(DataIntegrityViolationException.class);

        assertThat(saved).as("写入时没有检查").isTrue();
        assertThat(rules(id)).hasSize(1);
    }

    /**
     * 下发 Kong 之前要能提前检查,不能等配置加载后才在提交时失败。
     */
    @Test
    void deferredConstraintsCanBeCheckedBeforeCommitting() {
        long id = site("a.example.com", "/a", web);
        AtomicBoolean inserted = new AtomicBoolean();
        AtomicBoolean passed = new AtomicBoolean();

        assertThatThrownBy(() -> transaction.executeWithoutResult(status -> {
            jdbc.sql("""
                    insert into site_rules (site_id, position, path, type, websocket, spa_fallback)
                    values (?, 0, '/b', 'STATIC', false, false)""").param(id).update();
            inserted.set(true);
            constraints.check();
            passed.set(true);
        })).isInstanceOf(DataIntegrityViolationException.class);

        assertThat(inserted).isTrue();
        assertThat(passed).isFalse();
        assertThat(rules(id)).hasSize(1);
    }

    @Test
    void tableRejectsFieldsOfTheOtherRuleType() {
        assertThatThrownBy(() -> site("站点", ADMIN, List.of("a.example.com"), proxy("/", web).withStripPrefix(true)))
                .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("strip_prefix_check");
        assertThatThrownBy(() -> site("站点", ADMIN, List.of("b.example.com"), staticFiles("/").withReadTimeout(5)))
                .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("read_timeout_check");
    }

    // ---------- 站点 ----------

    @Test
    void updateChangesNameOwnerAndRedirect() {
        long alice = user("alice");
        long id = site("a.example.com", "/", web);
        SiteDomain site = find(id);
        site.modify("改名", alice, site.getDomains(), false, site.getRules(), "order-1");

        transaction.executeWithoutResult(status -> sites.update(site));

        assertThat(find(id)).extracting(SiteDomain::getName, SiteDomain::getOwnerId, SiteDomain::getOwnerName,
                SiteDomain::isForceHttps, SiteDomain::getExternalRef)
                .containsExactly("改名", alice, "alice", false, "order-1");
        assertThat(sites.isOwner(id, alice)).isTrue();
        assertThat(sites.isOwner(id, ADMIN)).isFalse();
        assertThat(sites.count(alice)).isOne();
        assertThat(sites.count(ADMIN)).isZero();
    }

    @Test
    void updateKeepsTheCurrentRelease() {
        long id = site("a.example.com", "/", web);
        releases.setCurrent(id, 7);

        update(id, names("a.example.com"), find(id).getRules());

        assertThat(find(id).getCurrentRelease()).isEqualTo(7);
    }

    @Test
    void externalRefIsUniqueForEachOwner() {
        long alice = user("alice");
        withExternalRef(ADMIN, "a.example.com", "order-1");
        withExternalRef(alice, "b.example.com", "order-1");
        withExternalRef(ADMIN, "c.example.com", null);
        withExternalRef(ADMIN, "d.example.com", null);

        assertThatThrownBy(() -> withExternalRef(ADMIN, "e.example.com", "order-1"))
                .isInstanceOf(DuplicateKeyException.class);
    }

    @Test
    void removingSiteRemovesItsDomainsAndRules() {
        long id = site("站点", ADMIN, List.of("a.example.com", "b.example.com"), proxy("/", web));
        long other = site("c.example.com", "/", web);

        sites.remove(id);

        assertThat(sites.findById(id)).isEmpty();
        assertThat(jdbc.sql("select domain from site_domains").query(String.class).list())
                .containsExactly("c.example.com");
        assertThat(jdbc.sql("select site_id from site_rules").query(Long.class).list()).containsExactly(other);
    }

    private long withExternalRef(long ownerId, String domain, String externalRef) {
        return sites.add(SiteDomain.create("站点", ownerId, names(domain), true, List.of(proxy("/", web)), externalRef));
    }

    private SiteDomain find(long id) {
        return sites.findById(id).orElseThrow();
    }

    private void update(long id, List<DomainName> domains, List<SiteRule> rules) {
        transaction.executeWithoutResult(status -> {
            SiteDomain site = find(id);
            site.modify(site.getName(), site.getOwnerId(), domains, site.isForceHttps(), rules, null);
            sites.update(site);
        });
    }

    private List<String> domains(long siteId) {
        return find(siteId).getDomains().stream().map(DomainName::getValue).toList();
    }

    private long domainId(String domain) {
        return jdbc.sql("select id from site_domains where domain = ?").param(domain).query(Long.class).single();
    }

    /**
     * 按顺序,每条为“编号 路径”。
     */
    private List<String> rules(long siteId) {
        return jdbc.sql("select id || ' ' || path from site_rules where site_id = ? order by position")
                .param(siteId).query(String.class).list();
    }

    private void makeOld() {
        jdbc.sql("update sites set updated_at = now() - interval '1 day'").update();
    }

    private List<Long> recentlyUpdated() {
        return jdbc.sql("select id from sites where updated_at > now() - interval '1 hour' order by id")
                .query(Long.class).list();
    }
}
