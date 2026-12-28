package com.fairylandfuture.gateway.infrastructure.persistence.repository;

import com.fairylandfuture.gateway.common.enums.PluginMode;
import com.fairylandfuture.gateway.domain.model.plugin.PluginConfigDomain;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.PluginTarget;
import com.fairylandfuture.gateway.domain.model.site.SiteDomain;
import com.fairylandfuture.gateway.domain.model.site.valueobject.SiteRule;
import com.fairylandfuture.gateway.infrastructure.InfrastructureTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;

import java.sql.Types;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

/**
 * 插件设置的读写。按所有者读取在 SiteListingRepositoryTest。
 */
class PluginRepositoryTest extends InfrastructureTest {

    private static final String RATE = "rate-limiting";

    private long web;
    private long siteId;
    private long first;
    private long second;

    @BeforeEach
    void createSite() {
        web = upstream("web", "web:80");
        siteId = site("站点", ADMIN, List.of("a.example.com"), proxy("/a", web), proxy("/b", web));
        first = sites.findById(siteId).orElseThrow().getRules().get(0).getId();
        second = sites.findById(siteId).orElseThrow().getRules().get(1).getId();
    }

    @Test
    void keepsOneSettingPerLevelAndPlugin() {
        plugin(PluginTarget.global(), RATE, Map.of("second", 1));
        plugin(PluginTarget.site(siteId), RATE, Map.of("second", 2));
        plugin(PluginTarget.rule(siteId, first), RATE, Map.of("second", 3));
        plugin(PluginTarget.rule(siteId, second), RATE, Map.of("second", 4));
        plugin(PluginTarget.site(siteId), "key-auth", Map.of());

        assertThat(config(PluginTarget.global(), RATE)).isEqualTo(Map.of("second", 1));
        assertThat(config(PluginTarget.site(siteId), RATE)).isEqualTo(Map.of("second", 2));
        assertThat(config(PluginTarget.rule(siteId, first), RATE)).isEqualTo(Map.of("second", 3));
        assertThat(config(PluginTarget.rule(siteId, second), RATE)).isEqualTo(Map.of("second", 4));
        assertThat(config(PluginTarget.site(siteId), "key-auth")).isEmpty();
        assertThat(plugins.find(PluginTarget.global(), "key-auth")).isEmpty();
        assertThat(plugins.findGlobal()).extracting(PluginConfigDomain::getTarget)
                .containsExactly(PluginTarget.global());
        assertThat(plugins.findBySite(siteId)).extracting(PluginConfigDomain::getTarget)
                .containsExactly(PluginTarget.site(siteId), PluginTarget.rule(siteId, first),
                        PluginTarget.rule(siteId, second), PluginTarget.site(siteId));
        assertThat(plugins.findAll()).hasSize(5);
    }

    @Test
    void savingAgainReplacesTheSettingInPlace() {
        PluginTarget target = PluginTarget.site(siteId);
        plugin(target, RATE, Map.of("second", 10, "minute", 100));
        long id = plugins.find(target, RATE).orElseThrow().getId();
        jdbc.sql("update plugin_configs set updated_at = now() - interval '1 day', created_at = now() - interval '1 day'")
                .update();

        plugin(target, RATE, Map.of("hour", 5));

        assertThat(plugins.findAll()).singleElement().satisfies(saved -> {
            assertThat(saved.getId()).isEqualTo(id);
            assertThat(saved.getConfig().toMap()).isEqualTo(Map.of("hour", 5));
            assertThat(saved.getUpdatedAt()).isAfter(saved.getCreatedAt());
        });
    }

    @Test
    void disabledSettingHasNoConfig() {
        PluginTarget target = PluginTarget.rule(siteId, first);
        plugin(target, RATE, Map.of("second", 1));

        plugins.save(PluginConfigDomain.builder().pluginName(RATE).target(target).mode(PluginMode.DISABLED).build());

        assertThat(plugins.find(target, RATE)).get().satisfies(saved -> {
            assertThat(saved.getMode()).isEqualTo(PluginMode.DISABLED);
            assertThat(saved.getConfig()).isNull();
        });
        assertThat(jdbc.sql("select count(*) from plugin_configs where config is null").query(Integer.class).single())
                .as("保存的是 SQL 的 NULL,不是 JSON 的 null").isOne();

        plugin(target, RATE, Map.of("second", 2));
        assertThat(config(target, RATE)).isEqualTo(Map.of("second", 2));
    }

    @Test
    void storesWhetherTheGlobalSettingIsEnforced() {
        plugin(PluginTarget.global(), RATE, Map.of("second", 1));
        PluginConfigDomain saved = plugins.find(PluginTarget.global(), RATE).orElseThrow();
        assertThat(saved.isEnforced()).isFalse();

        plugins.save(PluginConfigDomain.builder().pluginName(RATE).target(PluginTarget.global())
                .mode(PluginMode.OVERRIDE).config(saved.getConfig()).enforced(true).build());
        assertThat(plugins.find(PluginTarget.global(), RATE).orElseThrow().isEnforced()).isTrue();

        plugin(PluginTarget.global(), RATE, Map.of("second", 1));
        assertThat(plugins.find(PluginTarget.global(), RATE).orElseThrow().isEnforced()).isFalse();
    }

    @Test
    void storesConfigAsJsonbAndReadsEveryFieldType() {
        Map<String, Object> cors = Map.of("origins", List.of("https://app.example.com"), "methods", List.of("GET"),
                "headers", List.of("X-A"), "exposedHeaders", List.of("X-B"), "credentials", true, "maxAge", 600);

        plugin(PluginTarget.site(siteId), "cors", cors);
        plugin(PluginTarget.global(), "request-size-limiting", Map.of("allowedPayloadSize", 8, "sizeUnit", "kilobytes"));

        assertThat(config(PluginTarget.site(siteId), "cors")).isEqualTo(cors);
        assertThat(config(PluginTarget.global(), "request-size-limiting"))
                .isEqualTo(Map.of("allowedPayloadSize", 8, "sizeUnit", "kilobytes"));
        assertThat(jdbc.sql("""
                select concat_ws(' ', pg_typeof(config), jsonb_typeof(config), config ->> 'maxAge',
                                 config -> 'origins' ->> 0) from plugin_configs where plugin_name = 'cors'""")
                .query(String.class).single()).isEqualTo("jsonb object 600 https://app.example.com");
    }

    /**
     * 没有填写 allow 是沿用上级的白名单,空的 allow 是清空它,保存后仍然要能区分。
     */
    @Test
    void keepsOmittedAndEmptyListsApart() {
        plugin(PluginTarget.rule(siteId, first), "ip-restriction", Map.of("deny", List.of("192.0.2.1")));
        plugin(PluginTarget.rule(siteId, second), "ip-restriction",
                Map.of("allow", List.of(), "deny", List.of("192.0.2.1")));

        assertThat(config(PluginTarget.rule(siteId, first), "ip-restriction"))
                .isEqualTo(Map.of("deny", List.of("192.0.2.1")));
        assertThat(config(PluginTarget.rule(siteId, second), "ip-restriction"))
                .isEqualTo(Map.of("allow", List.of(), "deny", List.of("192.0.2.1")));
    }

    @Test
    void deletesOnlyTheNamedSetting() {
        plugin(PluginTarget.global(), RATE, Map.of("second", 1));
        plugin(PluginTarget.site(siteId), RATE, Map.of("second", 2));
        plugin(PluginTarget.rule(siteId, first), RATE, Map.of("second", 3));
        plugin(PluginTarget.rule(siteId, first), "key-auth", Map.of());
        plugin(PluginTarget.rule(siteId, second), RATE, Map.of("second", 4));

        assertThat(plugins.delete(PluginTarget.rule(siteId, first), RATE)).isTrue();
        assertThat(plugins.delete(PluginTarget.rule(siteId, first), RATE)).isFalse();

        assertThat(plugins.findAll()).extracting(PluginConfigDomain::getTarget, PluginConfigDomain::getPluginName)
                .containsExactly(tuple(PluginTarget.global(), RATE), tuple(PluginTarget.site(siteId), RATE),
                        tuple(PluginTarget.rule(siteId, first), "key-auth"),
                        tuple(PluginTarget.rule(siteId, second), RATE));
    }

    @Test
    void settingsFollowTheirRuleAndSite() {
        plugin(PluginTarget.global(), RATE, Map.of("second", 1));
        plugin(PluginTarget.site(siteId), RATE, Map.of("second", 2));
        plugin(PluginTarget.rule(siteId, first), RATE, Map.of("second", 3));
        plugin(PluginTarget.rule(siteId, second), RATE, Map.of("second", 4));

        SiteDomain site = sites.findById(siteId).orElseThrow();
        SiteRule moved = proxy("/moved", web).withId(second);
        site.modify("站点", ADMIN, site.getDomains(), true, List.of(moved), null);
        transaction.executeWithoutResult(status -> sites.update(site));

        assertThat(plugins.findAll()).as("删掉的规则带走自己的设置,原地修改的保留")
                .extracting(PluginConfigDomain::getTarget)
                .containsExactly(PluginTarget.global(), PluginTarget.site(siteId), PluginTarget.rule(siteId, second));

        sites.remove(siteId);
        assertThat(plugins.findAll()).extracting(PluginConfigDomain::getTarget).containsExactly(PluginTarget.global());
    }

    @Test
    void ruleSettingMustBelongToTheSiteOfTheRule() {
        long other = site("b.example.com", "/", web);

        assertThatThrownBy(() -> plugin(PluginTarget.rule(other, first), RATE, Map.of("second", 1)))
                .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("plugin_configs_rule_fkey");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            GLOBAL | false | DISABLED | null | false | plugin_configs_mode_check
            SITE   | true  | OVERRIDE | null | false | plugin_configs_mode_check
            SITE   | true  | OVERRIDE | []   | false | plugin_configs_mode_check
            SITE   | true  | DISABLED | {}   | false | plugin_configs_mode_check
            SITE   | true  | OVERRIDE | {}   | true  | plugin_configs_scope_check
            SITE   | false | OVERRIDE | {}   | false | plugin_configs_scope_check
            GLOBAL | true  | OVERRIDE | {}   | false | plugin_configs_scope_check
            RULE   | true  | OVERRIDE | {}   | false | plugin_configs_scope_check
            """)
    void tableRejectsInconsistentRows(String scope, boolean withSite, String mode, String config, boolean enforced,
                                      String constraint) {
        assertThatThrownBy(() -> insert(RATE, scope, withSite ? siteId : null, mode,
                "null".equals(config) ? null : config, enforced))
                .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining(constraint);
    }

    @Test
    void tableAllowsOnlyOneRowPerLevelAndPlugin() {
        plugin(PluginTarget.global(), RATE, Map.of("second", 1));
        plugin(PluginTarget.site(siteId), RATE, Map.of("second", 2));
        plugin(PluginTarget.rule(siteId, first), RATE, Map.of("second", 3));

        assertThatThrownBy(() -> insert(RATE, "GLOBAL", null, "OVERRIDE", "{}", false))
                .isInstanceOf(DuplicateKeyException.class);
        assertThatThrownBy(() -> insert(RATE, "SITE", siteId, "DISABLED", null, false))
                .isInstanceOf(DuplicateKeyException.class);
        assertThatThrownBy(() -> jdbc.sql("""
                insert into plugin_configs (plugin_name, scope_type, site_id, rule_id, mode)
                values ('rate-limiting', 'RULE', ?, ?, 'DISABLED')""").param(siteId).param(first).update())
                .isInstanceOf(DuplicateKeyException.class);
    }

    /**
     * 读不懂的设置不能跳过,否则已经生效的访问控制会悄悄消失。
     */
    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            unknown-plugin | SITE   | {}                | 不认识
            key-auth       | GLOBAL | {}                | 不能设置在这一层
            rate-limiting  | SITE   | {"second": 0}     | rate-limiting
            rate-limiting  | SITE   | {"seconds": 1}    | rate-limiting
            """)
    void refusesToReadInvalidRows(String name, String scope, String config, String reason) {
        insert(name, scope, "GLOBAL".equals(scope) ? null : siteId, "OVERRIDE", config, false);

        assertThatThrownBy(plugins::findAll).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("记录无效").hasMessageContaining(name).hasMessageContaining(reason);
    }

    private Map<String, Object> config(PluginTarget target, String name) {
        return plugins.find(target, name).orElseThrow().getConfig().toMap();
    }

    private void insert(String name, String scope, Long site, String mode, String config, boolean enforced) {
        jdbc.sql("""
                insert into plugin_configs (plugin_name, scope_type, site_id, mode, config, enforced)
                values (:name, :scope, cast(:site as bigint), :mode, cast(:config as jsonb), :enforced)""")
                .param("name", name).param("scope", scope).param("site", site, Types.BIGINT)
                .param("mode", mode).param("config", config, Types.VARCHAR).param("enforced", enforced)
                .update();
    }
}
