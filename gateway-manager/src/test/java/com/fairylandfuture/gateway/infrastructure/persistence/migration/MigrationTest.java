package com.fairylandfuture.gateway.infrastructure.persistence.migration;

import com.fairylandfuture.gateway.IntegrationTest;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;

import javax.sql.DataSource;
import java.sql.SQLException;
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
    @Autowired
    private DataSource dataSource;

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
    void migrate() throws SQLException {
        dropLegacyTables();
        jdbc.sql("delete from site_rules where path = '/dup'").update();
        jdbc.sql("delete from plugin_configs where plugin_name = 'unknown' or config @> '{\"second\": 0}'").update();
        runner.run();
        assertThat(ruleConstraints()).isEqualTo(DEFERRED);
    }

    @Test
    void ruleConstraintsAreDeferredAtStartup() {
        assertThat(ruleConstraints()).isEqualTo(DEFERRED);
        assertThat(completed()).containsExactly(1);
    }

    @Test
    void upgradesOldConstraintsOnce() {
        restoreOldConstraints();
        assertThat(ruleConstraints()).containsExactly("site_rules_site_id_position_key site_id,position immediate");

        runner.run();
        assertThat(ruleConstraints()).isEqualTo(DEFERRED);
        assertThat(completed()).containsExactly(1);
        List<Long> ids = constraintIds();

        jdbc.sql("delete from gateway_migrations").update();
        runner.run();
        assertThat(constraintIds()).as("已经符合的约束不重建").isEqualTo(ids);
        assertThat(completed()).containsExactly(1);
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

    /**
     * 0.2.x 的表和列,还没有执行过任何迁移。
     */
    private void createLegacyTables() throws SQLException {
        jdbc.sql("""
                alter table site_rules
                    add column require_key  boolean not null default false
                        constraint site_rules_require_key_check check (type = 'PROXY' or not require_key),
                    add column limit_second int,
                    add column limit_minute int,
                    add column limit_hour   int""").update();
        jdbc.sql("""
                create table site_ip_rules
                (
                    site_id  bigint not null references sites (id) on delete cascade,
                    position int    not null,
                    action   text   not null,
                    cidr     text   not null
                )""").update();
        jdbc.sql("delete from gateway_migrations").update();
        replaceConnections();
    }

    private void dropLegacyTables() throws SQLException {
        jdbc.sql("drop table if exists site_ip_rules").update();
        jdbc.sql("""
                alter table site_rules
                    drop column if exists require_key,
                    drop column if exists limit_second,
                    drop column if exists limit_minute,
                    drop column if exists limit_hour""").update();
        jdbc.sql("delete from gateway_migrations where version = 2").update();
        replaceConnections();
    }

    /**
     * 列变了,连接里已经准备好的查询会报错,见 SchemaTest。
     */
    private void replaceConnections() throws SQLException {
        dataSource.unwrap(HikariDataSource.class).getHikariPoolMXBean().softEvictConnections();
    }

    /**
     * 不转换也不读取 0.2.x 的访问控制,照常启动会让受保护的网站变成公开访问。
     */
    @ParameterizedTest
    @ValueSource(strings = {
            "insert into site_ip_rules (site_id, position, action, cidr) values (1, 0, 'ALLOW', '203.0.113.0/24')",
            "update site_rules set require_key = true where id = 1",
            "update site_rules set limit_hour = 1000 where id = 1"})
    void legacyProtectionStopsStartup(String protection) throws SQLException {
        createUpstream("web", "web:80");
        assertThat(createSite("a.example.com", "/", "web")).hasStatus(201);
        createLegacyTables();
        jdbc.sql(protection).update();

        assertThatThrownBy(runner::run).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("0.2.x 的访问控制").hasMessageContaining("manager 停止启动");
        assertThat(completed()).as("停止前没有执行任何迁移").isEmpty();
    }

    @Test
    void legacyDatabaseWithoutProtectionStarts() throws SQLException {
        createUpstream("web", "web:80");
        assertThat(createSite("a.example.com", "/", "web")).hasStatus(201);
        createLegacyTables();

        runner.run();

        assertThat(completed()).containsExactly(1);
        assertThat(createSite("b.example.com", "/", "web")).as("旧的列有默认值,不影响新增规则").hasStatus(201);
    }

    /**
     * 0.3.0 开发期间的版本已经转换过,旧的设置留在原来的位置。
     */
    @Test
    void convertedProtectionStarts() throws SQLException {
        createUpstream("web", "web:80");
        assertThat(createSite("a.example.com", "/", "web")).hasStatus(201);
        createLegacyTables();
        jdbc.sql("update site_rules set require_key = true where id = 1").update();
        jdbc.sql("insert into gateway_migrations (version, description) values (2, '已转换')").update();

        runner.run();

        assertThat(completed()).containsExactly(1, 2);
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
