package com.fairylandfuture.gateway.infrastructure.persistence.migration;

import com.fairylandfuture.gateway.IntegrationTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpMethod;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 启动时的迁移。启动时已经执行过一次,这里模拟旧版本的数据库再执行。
 */
class MigrationTest extends IntegrationTest {

    private static final List<String> DEFERRED = List.of(
            "site_rules_site_id_path_key site_id,path deferred",
            "site_rules_site_id_position_key site_id,position deferred");

    @Autowired
    private MigrationRunner runner;

    /**
     * site_rules 的唯一约束,每个为“名称 列 检查时机”。
     */
    private List<String> ruleConstraints() {
        return jdbc.sql("""
                select c.conname || ' ' ||
                       (select string_agg(a.attname, ',' order by k.ord)
                        from unnest(c.conkey) with ordinality k(attnum, ord)
                                 join pg_attribute a on a.attrelid = c.conrelid and a.attnum = k.attnum) || ' ' ||
                       case when c.condeferred then 'deferred' when c.condeferrable then 'deferrable' else 'immediate' end
                from pg_constraint c where c.conrelid = 'site_rules'::regclass and c.contype = 'u'
                order by c.conname""").query(String.class).list();
    }

    private List<Long> constraintIds() {
        return jdbc.sql("""
                select oid from pg_constraint where conrelid = 'site_rules'::regclass and contype = 'u' order by conname""")
                .query(Long.class).list();
    }

    private List<Integer> completed() {
        return jdbc.sql("select version from gateway_migrations order by version").query(Integer.class).list();
    }

    /**
     * 0.2.x 的约束:建表时自动命名、立即检查。
     */
    private void restoreOldConstraints() {
        jdbc.sql("""
                alter table site_rules
                    drop constraint if exists site_rules_site_id_position_key,
                    drop constraint if exists site_rules_site_id_path_key""").update();
        jdbc.sql("alter table site_rules add unique (site_id, position)").update();
        jdbc.sql("delete from gateway_migrations").update();
    }

    @AfterEach
    void migrate() {
        jdbc.sql("delete from site_rules where path = '/dup'").update();
        jdbc.sql("delete from site_ip_rules where cidr = 'bad'").update();
        jdbc.sql("delete from plugin_configs where plugin_name = 'unknown' or config @> '{\"second\": 0}'").update();
        runner.run();
        assertThat(ruleConstraints()).isEqualTo(DEFERRED);
    }

    @Test
    void ruleConstraintsAreDeferredAtStartup() {
        assertThat(ruleConstraints()).isEqualTo(DEFERRED);
        assertThat(completed()).containsExactly(1, 2);
    }

    @Test
    void upgradesOldConstraintsOnce() {
        restoreOldConstraints();
        assertThat(ruleConstraints()).containsExactly("site_rules_site_id_position_key site_id,position immediate");

        runner.run();
        assertThat(ruleConstraints()).isEqualTo(DEFERRED);
        assertThat(completed()).containsExactly(1, 2);
        List<Long> ids = constraintIds();

        jdbc.sql("delete from gateway_migrations").update();
        runner.run();
        assertThat(constraintIds()).as("已经符合的约束不重建").isEqualTo(ids);
        assertThat(completed()).containsExactly(1, 2);
    }

    /**
     * 失败时约束和完成记录一起回滚,下次启动重新执行。
     */
    @Test
    void failedStepIsRolledBack() {
        createUpstream("web", "web:80");
        assertThat(call(HttpMethod.POST, "/api/v1/sites", site("a.example.com", "/dup", "web"))).hasStatus(201);
        restoreOldConstraints();
        jdbc.sql("""
                insert into site_rules (site_id, position, path, type, upstream_id, websocket, spa_fallback)
                values (1, 1, '/dup', 'PROXY', 1, false, false)""").update();

        assertThatThrownBy(runner::run).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("迁移步骤 1(site_rules 的顺序和路径改为提交时检查是否重复)失败");
        assertThat(ruleConstraints()).containsExactly("site_rules_site_id_position_key site_id,position immediate");
        assertThat(completed()).isEmpty();
    }

    // ---------- 0.2.x 的访问控制 ----------

    private List<String> plugins() {
        return jdbc.sql("""
                select concat_ws(' ', scope_type, site_id, rule_id, plugin_name, mode, config::text) from plugin_configs
                order by site_id, rule_id nulls first, plugin_name""").query(String.class).list();
    }

    /**
     * 与 0.2.x 相同的站点。0.2.x 的访问控制直接写入原来的列和 site_ip_rules,再删除迁移的记录,模拟刚升级的数据库。
     */
    private void createLegacySites() {
        createUpstream("web", "web:80");
        assertThat(call(HttpMethod.POST, "/api/v1/sites", """
                {"name":"一","domains":["a.example.com","b.example.com"],
                 "rules":[{"path":"/","type":"STATIC","spaFallback":true},{"path":"/docs","type":"STATIC"},
                          {"path":"/api/","type":"PROXY","upstream":"web"},{"path":"/open/","type":"PROXY","upstream":"web"}]}
                """)).hasStatus(201);
        assertThat(call(HttpMethod.POST, "/api/v1/sites", """
                {"name":"二","domains":["c.example.com"],
                 "rules":[{"path":"/","type":"PROXY","upstream":"web"},{"path":"/s/","type":"STATIC"}]}"""))
                .hasStatus(201);
        assertThat(call(HttpMethod.POST, "/api/v1/sites", site("d.example.com", "/", "web"))).hasStatus(201);
        jdbc.sql("""
                insert into site_ip_rules (site_id, position, action, cidr)
                values (1, 0, 'ALLOW', '203.0.113.0/24'), (1, 1, 'ALLOW', '2001:db8::/32'), (1, 2, 'DENY', '203.0.113.9'),
                       (2, 0, 'DENY', '198.51.100.7')""").update();
        jdbc.sql("update site_rules set require_key = true, limit_second = 10, limit_minute = 300 where id = 3").update();
        jdbc.sql("update site_rules set limit_hour = 1000 where id = 4").update();
        jdbc.sql("update site_rules set require_key = true where id = 5").update();
        jdbc.sql("update site_rules set limit_minute = 60 where id = 6").update();
        jdbc.sql("delete from plugin_configs").update();
        jdbc.sql("delete from gateway_migrations where version = 2").update();
    }

    /**
     * kong/legacy-protection.yml 是 0.3.0 阶段 1 为同样的站点生成的配置。转换后生成的配置逐字节相同,Kong 已同步时不重新下发。
     */
    @Test
    void legacyProtectionIsConvertedWithoutRepublishing() throws IOException {
        createLegacySites();
        String legacy = new ClassPathResource("kong/legacy-protection.yml").getContentAsString(StandardCharsets.UTF_8);
        kong.config = legacy;
        kong.loads = 0;

        runner.run();

        assertThat(plugins()).containsExactly(
                "SITE 1 ip-restriction OVERRIDE {\"deny\": [\"203.0.113.9\"], \"allow\": [\"203.0.113.0/24\", \"2001:db8::/32\"]}",
                "RULE 1 3 key-auth OVERRIDE {}",
                "RULE 1 3 rate-limiting OVERRIDE {\"minute\": 300, \"second\": 10}",
                "RULE 1 4 rate-limiting OVERRIDE {\"hour\": 1000}",
                "SITE 2 ip-restriction OVERRIDE {\"deny\": [\"198.51.100.7\"]}",
                "RULE 2 5 key-auth OVERRIDE {}",
                "RULE 2 6 rate-limiting OVERRIDE {\"minute\": 60}");
        assertThat(completed()).containsExactly(1, 2);
        reconcile();
        assertThat(kong.loads).as("Kong 的配置没有变化").isZero();
        assertThat(kong.config).isEqualTo(legacy);
        assertThat(call(HttpMethod.GET, "/api/v1/sites/1", null)).bodyJson().isLenientlyEqualTo("""
                {"data":{"ipAllow":["203.0.113.0/24","2001:db8::/32"],"ipDeny":["203.0.113.9"],
                 "rules":[{"ruleId":1},{"ruleId":2},{"ruleId":3,"requireKey":true,"rateLimit":{"second":10,"minute":300}},
                          {"ruleId":4,"requireKey":false,"rateLimit":{"hour":1000}}]}}""");
    }

    /**
     * 按完成记录跳过,不靠“已有记录就不写”:删除的覆盖不会在重启后从旧的列恢复。
     */
    @Test
    void deletedOverridesAreNotRestoredOnRestart() {
        createLegacySites();
        runner.run();
        assertThat(call(HttpMethod.DELETE, "/api/v1/sites/1/rules/3/plugins/key-auth", null)).hasStatus(204);

        runner.run();

        assertThat(plugins()).noneMatch(plugin -> plugin.startsWith("RULE 1 3 key-auth"));
    }

    /**
     * 旧的 require_key 不再更新,它的约束已经删除:删除鉴权后可以把规则改为 STATIC。
     */
    @Test
    void ruleThatRequiredKeyCanBecomeStaticAfterRemovingKeyAuth() {
        createLegacySites();
        runner.run();
        String toStatic = """
                {"name":"二","domains":["c.example.com"],"preservePlugins":true,
                 "rules":[{"ruleId":5,"path":"/","type":"STATIC"},{"ruleId":6,"path":"/s/","type":"STATIC"}]}""";
        assertThat(call(HttpMethod.PUT, "/api/v1/sites/2", toStatic)).hasStatus(409).bodyJson()
                .isLenientlyEqualTo("{\"errorCode\":\"CONFLICT\",\"details\":{\"ruleId\":5,\"plugin\":\"key-auth\"}}");

        assertThat(call(HttpMethod.DELETE, "/api/v1/sites/2/rules/5/plugins/key-auth", null)).hasStatus(204);
        assertThat(call(HttpMethod.PUT, "/api/v1/sites/2", toStatic)).hasStatusOk();
        assertThat(jdbc.sql("select require_key from site_rules where id = 5").query(Boolean.class).single())
                .as("旧的列不再更新").isTrue();
    }

    @Test
    void failedConversionIsRolledBack() {
        createLegacySites();
        jdbc.sql("insert into site_ip_rules (site_id, position, action, cidr) values (3, 0, 'DENY', 'bad')").update();

        assertThatThrownBy(runner::run).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("迁移步骤 2");
        assertThat(plugins()).isEmpty();
        assertThat(completed()).containsExactly(1);
    }

    /**
     * 数据库里有不认识或无效的设置时停止启动,不跳过。
     */
    @Test
    void invalidPluginConfigsStopStartup() {
        createUpstream("web", "web:80");
        createSite("a.example.com", "/", "web");
        jdbc.sql("""
                insert into plugin_configs (plugin_name, scope_type, site_id, mode, config)
                values ('rate-limiting', 'SITE', 1, 'OVERRIDE', '{"second": 0}')""").update();
        assertThatThrownBy(runner::run).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("插件设置检查失败").hasMessageContaining("站点 1,插件 rate-limiting");

        jdbc.sql("delete from plugin_configs").update();
        jdbc.sql("""
                insert into plugin_configs (plugin_name, scope_type, mode, config)
                values ('unknown', 'GLOBAL', 'OVERRIDE', '{}')""").update();
        assertThatThrownBy(runner::run).hasMessageContaining("全局,插件 unknown").hasMessageContaining("不认识这个插件");
    }
}
