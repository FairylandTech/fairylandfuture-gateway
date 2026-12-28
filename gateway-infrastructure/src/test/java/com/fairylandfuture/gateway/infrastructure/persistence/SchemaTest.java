package com.fairylandfuture.gateway.infrastructure.persistence;

import com.baomidou.mybatisplus.core.metadata.TableFieldInfo;
import com.baomidou.mybatisplus.core.metadata.TableInfo;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fairylandfuture.gateway.common.enums.UserRole;
import com.fairylandfuture.gateway.domain.model.site.SiteDomain;
import com.fairylandfuture.gateway.domain.model.site.valueobject.SiteRule;
import com.fairylandfuture.gateway.domain.model.upstream.UpstreamDomain;
import com.fairylandfuture.gateway.domain.model.upstream.valueobject.Target;
import com.fairylandfuture.gateway.domain.model.user.UserDomain;
import com.fairylandfuture.gateway.infrastructure.InfrastructureTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

class SchemaTest extends InfrastructureTest {

    private static final String TABLES = """
            from pg_class t where t.relnamespace = 'public'::regnamespace and t.relkind = 'r'""";

    /**
     * 这个测试改过表结构。有一个测试在另一个线程里修改。
     */
    private volatile boolean altered;

    /**
     * 删掉了列和表的测试中途失败时也要恢复,否则后面的测试都会跟着失败。
     */
    @AfterEach
    void restoreSchema() throws SQLException {
        if (altered) {
            rerunSchema();
        }
    }

    private void alter(String sql) {
        altered = true;
        jdbc.sql(sql).update();
    }

    /**
     * manager 每次启动都会执行 schema.sql,已有的数据不能受影响。
     */
    @Test
    void schemaCanBeExecutedAgain() throws SQLException {
        site("a.example.com", "/", upstream("a", "a:80"));

        rerunSchema();

        assertThat(jdbc.sql("select name from users").query(String.class).list()).containsExactly("admin");
        assertThat(jdbc.sql("select domain from site_domains").query(String.class).list())
                .containsExactly("a.example.com");
    }

    /**
     * 从没有读超时的版本升级,已有的两种规则都要能通过新的约束。
     */
    @Test
    void addsReadTimeoutToExistingRules() throws SQLException {
        long upstream = upstream("a", "a:80");
        site("a", ADMIN, List.of("a.example.com"), staticFiles("/"), proxy("/api/", upstream));
        alter("alter table site_rules drop column read_timeout");

        rerunSchema();

        assertThat(jdbc.sql("select count(*) from site_rules where read_timeout is null").query(Integer.class).single())
                .isEqualTo(2);
    }

    /**
     * 从 0.2.1 升级:已有的静态规则仍按原来的路径查找文件,之后保存站点也不会改变它。
     */
    @Test
    void oldStaticRulesKeepTheirFilePaths() throws SQLException {
        long id = site("a", ADMIN, List.of("a.example.com"), staticFiles("/"), staticFiles("/docs/"));
        assertThat(kongConfig()).as("新建的规则去掉路径前缀").contains("strip_path: true", "-slash");
        alter("alter table site_rules drop column strip_prefix");
        alter("alter table sites drop column external_ref");
        alter("alter table certificates drop column waiting_dns");
        alter("drop table retained_certificates");

        rerunSchema();
        assertThat(kongConfig()).doesNotContain("strip_path: true", "-slash");

        // 修改站点时原有的规则原地修改,保留各自的值,只有新增的规则去掉前缀
        SiteDomain site = sites.findById(id).orElseThrow();
        List<SiteRule> rules = new ArrayList<>(site.getRules());
        rules.add(staticFiles("/new/"));
        saveRules(site, rules);
        assertThat(sites.findById(id).orElseThrow().getRules())
                .extracting(rule -> rule.getPath().getValue(), SiteRule::isStripPrefix)
                .containsExactly(tuple("/", false), tuple("/docs/", false), tuple("/new/", true));

        site = sites.findById(id).orElseThrow();
        saveRules(site, List.of(site.getRules().get(1).withStripPrefix(true)));
        assertThat(sites.findById(id).orElseThrow().getRules())
                .extracting(rule -> rule.getPath().getValue(), SiteRule::isStripPrefix)
                .containsExactly(tuple("/docs/", true));
        assertThat(kongConfig()).contains("strip_path: true", "-slash");
    }

    /**
     * 改表结构后,其他连接里已经在服务端准备好的查询,下次在事务里执行时报 cached plan must not change result type。
     * 执行完 schema.sql 要换掉连接池里的连接,否则之后用到这些连接的测试偶尔失败。
     */
    @Test
    void changesWorkAfterColumnsMove() throws Exception {
        // 先把 strip_prefix 移到最后:重新添加的列排在最后,原来就在最后的列删了再加,查询结果的列不变,测不出问题。
        // 这样下面重新添加 read_timeout 时列的顺序一定会变,与之前执行过哪些测试无关
        alter("alter table site_rules drop column strip_prefix");
        rerunSchema();
        long upstream = upstream("a", "a:80");
        site("a.example.com", "/", upstream);
        for (int i = 0; i < 6; i++) {
            transaction.execute(status -> sites.findAll()); // 同一个连接执行 5 次后,读取规则的查询在服务端准备好
        }
        // 拿住刚才用的连接,在另一个线程里改表结构,之后的修改还会用到它
        try (Connection _ = dataSource.getConnection(); var other = Executors.newSingleThreadExecutor()) {
            other.submit(() -> {
                alter("alter table site_rules drop column read_timeout");
                rerunSchema();
                return null;
            }).get();
        }

        List<SiteDomain> saved = transaction.execute(status -> {
            site("b.example.com", "/", upstream);
            return sites.findAll();
        });
        assertThat(saved).hasSize(2);
    }

    @Test
    void dataObjectsMatchTables() {
        List<TableInfo> mapped = TableInfoHelper.getTableInfos();
        assertThat(mapped).extracting(TableInfo::getTableName).containsExactlyInAnyOrderElementsOf(
                jdbc.sql("select t.relname " + TABLES).query(String.class).list());
        for (TableInfo table : mapped) {
            assertThat(Stream.concat(Stream.of(table.getKeyColumn()),
                    table.getFieldList().stream().map(TableFieldInfo::getColumn)))
                    .as(table.getTableName()).containsExactlyInAnyOrderElementsOf(
                            jdbc.sql("""
                                    select column_name from information_schema.columns
                                    where table_schema = 'public' and table_name = ?""")
                                    .param(table.getTableName()).query(String.class).list());
        }
    }

    @Test
    void everyTableHasCommonColumns() {
        assertThat(jdbc.sql("select t.relname " + TABLES + """
                 and (select count(*) from pg_attribute a where a.attrelid = t.oid
                      and a.attname in ('id', 'enabled', 'created_at', 'updated_at')) <> 4""")
                .query(String.class).list()).isEmpty();
    }

    @Test
    void everyTableAndColumnHasComment() {
        assertThat(jdbc.sql("select t.relname " + TABLES + " and obj_description(t.oid, 'pg_class') is null")
                .query(String.class).list()).isEmpty();
        assertThat(jdbc.sql("""
                select a.attrelid::regclass || '.' || a.attname from pg_attribute a
                where a.attnum > 0 and not a.attisdropped and col_description(a.attrelid, a.attnum) is null
                  and a.attrelid in (select t.oid\s""" + TABLES + ")")
                .query(String.class).list()).isEmpty();
    }

    @Test
    void updatedAtChangesWhenRowIsModified() {
        long upstreamId = upstream("a", "a:80");
        long userId = user("t");
        OffsetDateTime upstream = updatedAt("upstreams", "a");
        OffsetDateTime user = updatedAt("users", "t");

        UpstreamDomain moved = upstreams.findById(upstreamId).orElseThrow();
        moved.modify("a", List.of(Target.parse("b:80")));
        upstreams.update(moved);
        UserDomain disabled = users.findById(userId).orElseThrow();
        disabled.modify(UserRole.USER, false);
        users.update(disabled);

        assertThat(updatedAt("upstreams", "a")).isAfter(upstream);
        assertThat(updatedAt("users", "t")).isAfter(user);
    }

    @Test
    void updatedAtStaysWhenReleaseIsSwitched() {
        long id = site("a.example.com", "/", upstream("a", "a:80"));
        OffsetDateTime site = updatedAt("sites", "测试站点");

        releases.setCurrent(id, 2);

        assertThat(releases.findCurrent(id)).contains(2);
        assertThat(updatedAt("sites", "测试站点")).isEqualTo(site);
    }

    private void saveRules(SiteDomain site, List<SiteRule> rules) {
        site.modify(site.getName(), site.getOwnerId(), site.getDomains(), site.isForceHttps(), rules,
                site.getExternalRef());
        // 规则的唯一约束在提交时才检查,与生产一样在事务里保存
        transaction.executeWithoutResult(status -> sites.update(site));
    }

    private OffsetDateTime updatedAt(String table, String name) {
        return jdbc.sql("select updated_at from " + table + " where name = ?").param(name)
                .query(OffsetDateTime.class).single();
    }
}
