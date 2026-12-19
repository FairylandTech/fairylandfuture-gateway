package com.fairylandfuture.gateway.infrastructure.persistence.migration;

import com.fairylandfuture.gateway.IntegrationTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;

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
}
