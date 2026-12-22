package com.fairylandfuture.gateway.application.testkit;

import com.fairylandfuture.gateway.application.contract.shared.PluginLocation;
import com.fairylandfuture.gateway.application.testkit.Rows.CertificateRow;
import com.fairylandfuture.gateway.application.testkit.Rows.SiteDomainRow;
import com.fairylandfuture.gateway.application.testkit.Rows.SiteRuleRow;
import com.fairylandfuture.gateway.application.testkit.Rows.UserRow;
import com.fairylandfuture.gateway.common.enums.ErrorCode;
import com.fairylandfuture.gateway.common.enums.PluginMode;
import com.fairylandfuture.gateway.common.enums.SiteRuleType;
import com.fairylandfuture.gateway.common.enums.UserRole;
import com.fairylandfuture.gateway.common.exception.DomainException.Type;
import com.fairylandfuture.gateway.domain.model.plugin.PluginConfigDomain;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.PluginTarget;
import com.fairylandfuture.gateway.domain.model.site.valueobject.DomainName;
import com.fairylandfuture.gateway.domain.model.site.valueobject.SiteKeySecret;
import com.fairylandfuture.gateway.domain.model.upstream.UpstreamDomain;
import com.fairylandfuture.gateway.domain.model.upstream.valueobject.Target;
import com.fairylandfuture.gateway.domain.model.user.UserDomain;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.List;
import java.util.Map;

import static com.fairylandfuture.gateway.application.testkit.Commands.override;
import static com.fairylandfuture.gateway.application.testkit.Commands.proxy;
import static com.fairylandfuture.gateway.application.testkit.Commands.site;
import static com.fairylandfuture.gateway.application.testkit.Commands.staticFiles;
import static com.fairylandfuture.gateway.application.testkit.DomainAssertions.assertRejected;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 内存数据的行为要与 schema.sql 和仓储的真实实现一致:编号、约束、级联删除和回滚。
 */
class MemoryDatabaseTest {

    private final GatewayFixture gateway = new GatewayFixture();
    private final MemoryDatabase database = gateway.database;

    private static SiteRuleRow staticRule(long siteId, int position, String path) {
        SiteRuleRow rule = new SiteRuleRow();
        rule.siteId = siteId;
        rule.position = position;
        rule.path = path;
        rule.type = SiteRuleType.STATIC;
        return rule;
    }

    private void createSite() {
        gateway.createUpstream("web", "web:80");
        gateway.createSite(site("a.example.com", proxy("/", "web"), staticFiles("/docs/")).build());
    }

    @Test
    void startsWithTheBuiltInAdmin() {
        assertThat(database.users.rows()).singleElement().satisfies(admin -> {
            assertThat(admin.id).isEqualTo(UserDomain.BUILT_IN_ID);
            assertThat(admin.name).isEqualTo("admin");
            assertThat(admin.role).isEqualTo(UserRole.ADMIN);
        });
    }

    @Test
    void rollbackRestoresTheSameRowObjects() {
        createSite();
        SiteRuleRow kept = database.siteRules.get(1);
        SiteRuleRow removed = database.siteRules.get(2);

        assertThatThrownBy(() -> gateway.transaction.executeWithoutResult(status -> {
            kept.path = "/changed";
            database.siteRules.delete(rule -> rule == removed);
            database.siteRules.insert(staticRule(1, 5, "/new"));
            throw new IllegalStateException("失败");
        })).hasMessage("失败");

        assertThat(kept.path).as("测试手里的引用仍然是表里的那一行").isEqualTo("/");
        assertThat(database.siteRules.rows()).containsExactly(kept, removed);
        assertThat(gateway.transaction.rollbacks()).isEqualTo(1);
    }

    @Test
    void idsAreNotReusedAfterRollbackOrFailedInsert() {
        assertThatThrownBy(() -> gateway.transaction.executeWithoutResult(status -> {
            gateway.createUser("rolled-back");
            throw new IllegalStateException("失败");
        })).hasMessage("失败");
        UserRow duplicate = new UserRow();
        duplicate.name = "admin";
        duplicate.role = UserRole.USER;
        assertThatThrownBy(() -> database.users.insert(duplicate)).isInstanceOf(DuplicateKeyException.class);

        assertThat(gateway.createUser("alice").getUserId()).isEqualTo(4);
    }

    @Test
    void nestedTransactionsJoinTheOuterOne() {
        assertThatThrownBy(() -> gateway.transaction.executeWithoutResult(outer -> {
            gateway.transaction.executeWithoutResult(inner -> gateway.createUser("alice"));
            throw new IllegalStateException("外层失败");
        })).hasMessage("外层失败");

        assertThat(database.users.size()).as("内层的修改随外层回滚").isEqualTo(1);
        assertThat(gateway.transaction.begun()).isEqualTo(1);
    }

    @Test
    void commitFailureRollsBack() {
        gateway.transaction.failNextCommit(new IllegalStateException("连接断开"));

        assertThatThrownBy(() -> gateway.transaction.executeWithoutResult(status -> gateway.createUser("alice")))
                .hasMessage("连接断开");

        assertThat(database.users.size()).isEqualTo(1);
        gateway.transaction.executeWithoutResult(status -> gateway.createUser("alice"));
        assertThat(database.users.size()).as("只影响一次提交").isEqualTo(2);
    }

    @Test
    void ruleOrderAndPathAreCheckedAtCommit() {
        createSite();

        gateway.transaction.executeWithoutResult(status -> {
            database.siteRules.get(1).position = 1;
            database.siteRules.get(2).position = 0;
        });
        assertThat(database.rulesOf(1)).extracting(rule -> rule.id).as("事务中间可以重复").containsExactly(2L, 1L);

        assertThatThrownBy(() -> gateway.transaction.executeWithoutResult(
                status -> database.siteRules.insert(staticRule(1, 2, "/docs/"))))
                .isInstanceOf(DuplicateKeyException.class).hasMessageContaining("site_rules_site_id_path_key");
        assertThat(database.siteRules.size()).isEqualTo(2);
    }

    @Test
    void rejectsRowsThatBreakCheckConstraintsOrForeignKeys() {
        createSite();
        SiteRuleRow proxyWithoutUpstream = staticRule(1, 2, "/api/");
        proxyWithoutUpstream.type = SiteRuleType.PROXY;
        SiteRuleRow withoutSite = staticRule(9, 0, "/");

        assertThatThrownBy(() -> database.siteRules.insert(proxyWithoutUpstream))
                .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("site_rules_type_check");
        assertThatThrownBy(() -> database.siteRules.insert(withoutSite))
                .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("site_rules_site_id_fkey");
        SiteRuleRow rule = database.siteRules.get(1);
        assertThatThrownBy(() -> database.siteRules.update(rule, row -> row.readTimeout = 0))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(rule.readTimeout).as("失败的修改没有生效").isNull();
    }

    @Test
    void deletingSiteCascades() throws IOException {
        createSite();
        gateway.createSite("b.example.com", "/", "web");
        gateway.siteKeyService.create(1, "ci");
        gateway.pluginService.put(gateway.admin, PluginLocation.rule(1, 1), "rate-limiting",
                override(Map.of("second", 5)));
        gateway.pluginService.put(gateway.admin, PluginLocation.site(1), "rate-limiting",
                override(Map.of("second", 9)));
        gateway.releaseService.publish(1, new ByteArrayInputStream(new byte[]{1}));
        gateway.certificateIssuer.runOnce();

        gateway.sites.remove(1);

        assertThat(database.siteDomains.rows()).extracting(domain -> domain.domain).containsExactly("b.example.com");
        assertThat(database.certificates.rows()).extracting(certificate -> certificate.domain)
                .containsExactly("b.example.com");
        assertThat(database.siteRules.rows()).extracting(rule -> rule.siteId).containsExactly(2L);
        assertThat(database.pluginConfigs.size()).isZero();
        assertThat(database.siteKeys.size()).isZero();
        assertThat(database.releases.size()).isZero();
    }

    @Test
    void deletingRuleCascadesToItsPlugins() {
        createSite();
        gateway.plugins.save(PluginConfigDomain.builder().pluginName("key-auth").target(PluginTarget.rule(1, 1))
                .mode(PluginMode.DISABLED).build());

        database.siteRules.delete(rule -> rule.id == 1);

        assertThat(database.pluginConfigs.size()).isZero();
    }

    @Test
    void usersWithSitesCannotBeRemoved() {
        long alice = gateway.createUser("alice").getUserId();
        gateway.createUpstream("web", "web:80");
        gateway.createSite(site("a.example.com", proxy("/", "web")).owner("alice").build());
        gateway.apiKeyService.create(gateway.admin, alice, "k", null);
        UserDomain user = gateway.users.findById(alice).orElseThrow();

        assertRejected(() -> gateway.users.remove(user), Type.CONFLICT, ErrorCode.CONFLICT)
                .withMessage("用户名下还有站点,请先转交或删除:alice");

        gateway.siteService.delete(1);
        gateway.users.remove(user);
        assertThat(database.apiKeys.size()).as("密钥随用户删除").isZero();
    }

    @Test
    void duplicateNamesFailLikeTheRealRepositories() {
        gateway.createUpstream("web", "web:80");

        assertRejected(() -> gateway.users.add(UserDomain.create("admin", UserRole.USER)), Type.CONFLICT,
                ErrorCode.CONFLICT).withMessage("用户名已存在:admin");
        assertThatThrownBy(() -> gateway.upstreams.add(UpstreamDomain.create("web", List.of(new Target("b", 80)))))
                .as("后端的重名由用例先检查,仓储直接抛出数据库的异常").isInstanceOf(DuplicateKeyException.class);
    }

    @Test
    void upstreamsInUseCannotBeRemoved() {
        createSite();

        assertThatThrownBy(() -> gateway.upstreams.remove(1)).isInstanceOf(DataIntegrityViolationException.class);
    }

    /**
     * insert ... on conflict 先取编号再发现冲突。域名记录的编号用于证书列表的翻页。
     */
    @Test
    void existingDomainsUseUpAnId() {
        createSite();

        gateway.sites.addDomains(1, List.of(DomainName.parse("a.example.com"), DomainName.parse("b.example.com")));

        assertThat(database.domainsOf(1)).extracting(domain -> domain.id + " " + domain.domain + " " + domain.position)
                .containsExactly("1 a.example.com 1", "3 b.example.com 2");
    }

    @Test
    void movingDomainsKeepsTheirCertificates() {
        createSite();
        gateway.createSite("b.example.com", "/", "web");
        gateway.certificateIssuer.runOnce();
        CertificateRow certificate = database.certificate("a.example.com");

        gateway.sites.moveDomains(List.of(DomainName.parse("a.example.com")), 1, 2);

        assertThat(database.domainsOf(2)).extracting(domain -> domain.domain)
                .containsExactly("b.example.com", "a.example.com");
        assertThat(database.certificates.rows()).contains(certificate);
        SiteDomainRow moved = database.domainsOf(2).getLast();
        database.siteDomains.delete(domain -> domain == moved);
        assertThat(database.certificates.rows()).as("删除域名时证书一起删除").doesNotContain(certificate);
    }

    @Test
    void siteKeysNeedAnExistingSite() {
        assertThatThrownBy(() -> gateway.siteKeys.add(9, "ci", SiteKeySecret.generate()))
                .isInstanceOf(DataIntegrityViolationException.class);
    }
}
