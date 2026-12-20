package com.fairylandfuture.gateway.infrastructure.persistence;

import com.baomidou.mybatisplus.core.metadata.TableFieldInfo;
import com.baomidou.mybatisplus.core.metadata.TableInfo;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fairylandfuture.gateway.IntegrationTest;
import com.fairylandfuture.gateway.domain.repository.ReleaseRepository;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class SchemaTest extends IntegrationTest {

    private static final String TABLES = """
            from pg_class t where t.relnamespace = 'public'::regnamespace and t.relkind = 'r'""";

    @Autowired
    private ReleaseRepository releases;
    @Autowired
    private DataSource dataSource;

    /**
     * manager 每次启动都会执行 schema.sql,已有的数据不能受影响。
     */
    @Test
    void schemaCanBeExecutedAgain() throws SQLException {
        createUpstream("a", "a:80");
        createSite("a.example.com", "/", "a");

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
        createUpstream("a", "a:80");
        assertThat(call(HttpMethod.POST, "/api/v1/sites", """
                {"name":"a","domains":["a.example.com"],"rules":[
                  {"path":"/","type":"STATIC"},{"path":"/api/","type":"PROXY","upstream":"a"}]}""")).hasStatus(201);
        jdbc.sql("alter table site_rules drop column read_timeout").update();

        rerunSchema();

        assertThat(jdbc.sql("select count(*) from site_rules where read_timeout is null").query(Integer.class).single())
                .isEqualTo(2);
    }

    /**
     * 从 0.2.1 升级:已有的静态规则仍按原来的路径查找文件,旧的调用方修改站点也不会改变它。
     */
    @Test
    void oldStaticRulesKeepTheirFilePaths() throws SQLException {
        String site = """
                {"name":"a","domains":["a.example.com"],"rules":[
                  {"path":"/","type":"STATIC"},{"path":"/docs/","type":"STATIC"}%s]}""";
        assertThat(call(HttpMethod.POST, "/api/v1/sites", site.formatted(""))).hasStatus(201).bodyText()
                .doesNotContain("\"stripPrefix\":false");
        jdbc.sql("alter table site_rules drop column strip_prefix").update();
        jdbc.sql("alter table sites drop column external_ref").update();
        jdbc.sql("alter table certificates drop column waiting_dns").update();
        jdbc.sql("drop table retained_certificates").update();

        rerunSchema();
        reconcile();
        assertThat(kong.config).doesNotContain("strip_path: true", "-slash");

        assertThat(call(HttpMethod.PUT, "/api/v1/sites/1", site.formatted(",{\"path\":\"/new/\",\"type\":\"STATIC\"}")))
                .hasStatusOk().bodyJson().isLenientlyEqualTo("""
                        {"data":{"rules":[{"path":"/"},{"path":"/docs/","stripPrefix":false},
                                          {"path":"/new/","stripPrefix":true}]}}""");
        assertThat(call(HttpMethod.PUT, "/api/v1/sites/1", """
                {"name":"a","domains":["a.example.com"],"rules":[{"path":"/docs","type":"STATIC","stripPrefix":true}]}"""))
                .hasStatusOk().bodyText().contains("\"stripPrefix\":true");
    }

    /**
     * 改表结构后,其他连接里已经在服务端准备好的查询,下次在事务里执行时报 cached plan must not change result type。
     * 执行完 schema.sql 要换掉连接池里的连接,否则之后用到这些连接的测试偶尔失败。
     */
    @Test
    void changesWorkAfterColumnsMove() throws Exception {
        createUpstream("a", "a:80");
        createSite("a.example.com", "/", "a");
        for (int i = 0; i < 6; i++) {
            reconcile(); // 同一个连接执行 5 次后,读取规则的查询在服务端准备好
        }
        // 拿住刚才用的连接,在另一个线程里改表结构,之后的修改还会用到它
        try (Connection _ = dataSource.getConnection(); var other = Executors.newSingleThreadExecutor()) {
            other.submit(() -> {
                jdbc.sql("alter table site_rules drop column read_timeout").update();
                rerunSchema();
                return null;
            }).get();
        }

        assertThat(createSite("b.example.com", "/", "a")).hasStatus(201);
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
        createUpstream("a", "a:80");
        call(HttpMethod.POST, "/api/v1/users", "{\"name\":\"t\",\"role\":\"USER\"}");
        OffsetDateTime upstream = updatedAt("upstreams", "a");
        OffsetDateTime user = updatedAt("users", "t");

        assertThat(call(HttpMethod.PUT, "/api/v1/upstreams/1", upstream("a", "b:80"))).hasStatusOk();
        long id = jdbc.sql("select id from users where name = 't'").query(Long.class).single();
        assertThat(call(HttpMethod.PUT, "/api/v1/users/" + id, "{\"role\":\"USER\",\"enabled\":false}")).hasStatusOk();

        assertThat(updatedAt("upstreams", "a")).isAfter(upstream);
        assertThat(updatedAt("users", "t")).isAfter(user);
    }

    @Test
    void updatedAtStaysWhenReleaseIsSwitched() {
        createUpstream("a", "a:80");
        createSite("a.example.com", "/", "a");
        OffsetDateTime site = updatedAt("sites", "测试站点");

        releases.setCurrent(1, 2);

        assertThat(releases.findCurrent(1)).contains(2);
        assertThat(updatedAt("sites", "测试站点")).isEqualTo(site);
    }

    /**
     * 执行 schema.sql,再换掉连接池里的所有连接:列的位置变了,连接里准备好的查询会报错,见 changesWorkAfterColumnsMove。
     * 正在使用的连接在归还时关闭。
     */
    private void rerunSchema() throws SQLException {
        new ResourceDatabasePopulator(new ClassPathResource("schema.sql")).execute(dataSource);
        dataSource.unwrap(HikariDataSource.class).getHikariPoolMXBean().softEvictConnections();
    }

    private OffsetDateTime updatedAt(String table, String name) {
        return jdbc.sql("select updated_at from " + table + " where name = ?").param(name)
                .query(OffsetDateTime.class).single();
    }
}
