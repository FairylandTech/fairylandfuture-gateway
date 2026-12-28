package com.fairylandfuture.gateway.infrastructure;

import com.fairylandfuture.gateway.common.enums.PluginMode;
import com.fairylandfuture.gateway.common.enums.UserRole;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.IssuedCertificate;
import com.fairylandfuture.gateway.domain.model.plugin.PluginConfigDomain;
import com.fairylandfuture.gateway.domain.model.plugin.PluginSnapshot;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.PluginCatalog;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.PluginTarget;
import com.fairylandfuture.gateway.domain.model.proxy.valueobject.ProxyConfiguration;
import com.fairylandfuture.gateway.domain.model.site.SiteDomain;
import com.fairylandfuture.gateway.domain.model.site.valueobject.AdminHost;
import com.fairylandfuture.gateway.domain.model.site.valueobject.DomainName;
import com.fairylandfuture.gateway.domain.model.site.valueobject.RulePath;
import com.fairylandfuture.gateway.domain.model.site.valueobject.SiteRule;
import com.fairylandfuture.gateway.domain.model.upstream.UpstreamDomain;
import com.fairylandfuture.gateway.domain.model.upstream.valueobject.Target;
import com.fairylandfuture.gateway.domain.model.user.ApiKeyDomain;
import com.fairylandfuture.gateway.domain.model.user.UserDomain;
import com.fairylandfuture.gateway.domain.model.user.valueobject.ApiKeySecret;
import com.fairylandfuture.gateway.domain.repository.AcmeAccountRepository;
import com.fairylandfuture.gateway.domain.repository.ApiKeyRepository;
import com.fairylandfuture.gateway.domain.repository.AuditLogRepository;
import com.fairylandfuture.gateway.domain.repository.CertificateRepository;
import com.fairylandfuture.gateway.domain.repository.ChallengeRepository;
import com.fairylandfuture.gateway.domain.repository.PluginRepository;
import com.fairylandfuture.gateway.domain.repository.ReleaseRepository;
import com.fairylandfuture.gateway.domain.repository.SiteKeyRepository;
import com.fairylandfuture.gateway.domain.repository.SiteRepository;
import com.fairylandfuture.gateway.domain.repository.UpstreamRepository;
import com.fairylandfuture.gateway.domain.repository.UserRepository;
import com.fairylandfuture.gateway.domain.service.PluginResolver;
import com.fairylandfuture.gateway.infrastructure.adapter.kong.KongConfigs;
import com.zaxxer.hikari.HikariDataSource;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.FileSystemUtils;

import javax.sql.DataSource;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * 只有基础设施层的应用,加上真实的 Postgres。仓储、Mapper、迁移和配置都是生产用的类,没有 application 和 interfaces,
 * 也没有 Kong 和证书机构。所有子类共用一个 Postgres 和一个 Spring 上下文。
 * <p>
 * 启动的过程与生产相同:先执行 schema.sql,再由 MigrationRunner 执行迁移和启动检查。
 * 每个测试开始前数据都被清空,只留下内置管理员 {@link #ADMIN}。站点、后端、规则等的编号重新从 1 开始,用户的编号不重置。
 * <p>
 * 用法:继承这个类,用下面的方法准备数据,再调用要测的仓储。
 * <pre>
 * class SiteSearchTest extends InfrastructureTest {
 *
 *     &#64;Test
 *     void findsSiteByDomain() {
 *         long web = upstream("web", "web:80");
 *         long alice = user("alice");
 *         site("a.example.com", "/", web);
 *         site("商城", alice, List.of("shop.example.com"), staticFiles("/"), proxy("/api/", web));
 *
 *         assertThat(sites.search(SearchKeyword.parse("shop"), null, 10)).hasSize(1);
 *     }
 * }
 * </pre>
 * <ul>
 * <li>准备数据:{@link #user}、{@link #upstream}、{@link #site}、{@link #proxy} 和 {@link #staticFiles}、
 * {@link #certificate}、{@link #apiKey}、{@link #plugin}。它们都通过仓储保存,其他情况直接调用仓储或用 {@link #jdbc} 执行 SQL,
 * 例如把证书的 next_attempt_at 改到过去。</li>
 * <li>仓储:{@link #sites} 等字段的类型是领域层的接口,注入的是这个模块的实现。实现类和迁移的类只在包内可见,
 * 测试类与被测的类放在同一个包里,就可以直接注入它们。</li>
 * <li>事务:仓储的每次调用各自提交。要在一个事务里完成的操作放进 {@link #transaction},
 * 例如交换两条规则的路径,约束在提交时才检查。</li>
 * <li>Kong 配置:{@link #kongConfig()} 由数据库里的数据生成 kong.yml 的内容,只生成,不下发。</li>
 * <li>表结构:{@link #rerunSchema()} 像重启 manager 一样再执行一遍 schema.sql。
 * 测试里改了表结构(删列、加旧版本的列)的,结束前要改回去,并调用 {@link #replaceConnections()}。</li>
 * <li>设置:写在这个类的 {@code @SpringBootTest} 上。要用别的值时在子类上加 {@code @TestPropertySource},
 * 这样的子类会另外启动一个上下文,仍然共用同一个 Postgres。数据源和两个目录不能这样修改。
 * 每个上下文占用 10 个数据库连接,Postgres 最多 100 个,所以设置不同的子类不能太多。</li>
 * </ul>
 * 需要数据库,{@code mvn test -DexcludedGroups=integration} 时跳过。
 */
@Tag("integration")
@SpringBootTest(classes = InfrastructureTestApplication.class, webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {
                // application.yml 在 gateway-bootstrap,这个模块读不到,以下几项与它相同
                "spring.sql.init.mode=always",
                "spring.sql.init.schema-locations=classpath:schema.sql",
                "mybatis-plus.global-config.banner=false",
                "mybatis-plus.configuration.local-cache-scope=statement",
                "gateway.max-domains=1000",
                "gateway.reserved-hosts=kong,manager,static,postgres,admin-web",
                "gateway.control-subnet=172.30.0.0/24",
                "gateway.reconcile-initial-delay=5s",
                "gateway.reconcile-interval=1m",
                "gateway.acme.check-interval=15s",
                "gateway.acme.retain-removed=7d",
                // 测试用的值,与 gateway-bootstrap 的 IntegrationTest 相同
                "gateway.admin-key=test-admin-key-0123456789-0123456789",
                "gateway.master-key=0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
                "gateway.release.max-upload=1MB",
                "gateway.release.max-extracted=2MB",
                "gateway.release.max-files=10",
                "gateway.release.keep=3",
                "gateway.acme.terms-agreed=true",
                // 这两个地址没有监听:意外访问 Kong 或证书机构时马上失败,不会连到真的服务
                "gateway.kong-admin-url=http://127.0.0.1:1",
                "gateway.acme.directory=" + InfrastructureTest.DIRECTORY})
public abstract class InfrastructureTest {

    /**
     * 内置管理员的编号,由 schema.sql 创建。
     */
    protected static final long ADMIN = UserDomain.BUILT_IN_ID;
    /**
     * 设置里的证书机构地址,{@link #certificate} 保存的证书由它签发。
     */
    protected static final String DIRECTORY = "http://127.0.0.1:1/acme";

    private static final Path configDir;
    private static final EmbeddedPostgres postgres;

    static {
        try {
            configDir = Files.createTempDirectory("gateway-infrastructure-test");
            postgres = EmbeddedPostgres.start();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try {
                FileSystemUtils.deleteRecursively(configDir);
            } catch (IOException e) {
                // 留下的只是临时目录里的几个文件
            }
        }));
    }

    @Autowired
    protected JdbcClient jdbc;
    @Autowired
    protected DataSource dataSource;
    @Autowired
    protected TransactionTemplate transaction;
    @Autowired
    protected UserRepository users;
    @Autowired
    protected ApiKeyRepository apiKeys;
    @Autowired
    protected UpstreamRepository upstreams;
    @Autowired
    protected SiteRepository sites;
    @Autowired
    protected SiteKeyRepository siteKeys;
    @Autowired
    protected ReleaseRepository releases;
    @Autowired
    protected PluginRepository plugins;
    @Autowired
    protected CertificateRepository certificates;
    @Autowired
    protected AcmeAccountRepository accounts;
    @Autowired
    protected ChallengeRepository challenges;
    @Autowired
    protected AuditLogRepository auditLogs;
    @Autowired
    private PluginResolver pluginResolver;
    @Autowired
    private AdminHost adminHost;

    /**
     * 只放每次运行都不同的值。这里的值优先于 @TestPropertySource,子类改不了,其他设置写在类上的 properties 里。
     */
    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> postgres.getJdbcUrl("postgres", "postgres"));
        registry.add("spring.datasource.username", () -> "postgres");
        registry.add("spring.datasource.hikari.connection-timeout", () -> "2000"); // 连接泄漏时尽快失败
        registry.add("gateway.kong-config-file", InfrastructureTest::kongYml);
        registry.add("gateway.sites-dir", InfrastructureTest::sitesDir);
    }

    protected static Path kongYml() {
        return configDir.resolve("kong.yml");
    }

    protected static Path sitesDir() {
        return configDir.resolve("sites");
    }

    /**
     * 转发到后端的规则,不支持 WebSocket。
     */
    protected static SiteRule proxy(String path, long upstreamId) {
        return SiteRule.proxy(RulePath.parse(path), upstreamId, null, false);
    }

    /**
     * 静态文件的规则。与新建的规则一样,查找文件前先去掉路径前缀。
     */
    protected static SiteRule staticFiles(String path) {
        return SiteRule.staticFiles(RulePath.parse(path), false);
    }

    @BeforeEach
    void resetDatabase() throws IOException {
        jdbc.sql("truncate sites, upstreams, acme_accounts, acme_challenges, retained_certificates restart identity cascade").update();
        jdbc.sql("delete from users where id > 1").update();
        jdbc.sql("truncate audit_logs, api_keys restart identity").update();
        Files.deleteIfExists(kongYml());
    }

    /**
     * 普通用户,返回编号。
     */
    protected long user(String name) {
        return user(name, UserRole.USER);
    }

    protected long user(String name, UserRole role) {
        return users.add(UserDomain.create(name, role));
    }

    /**
     * 后端,返回编号。targets 的格式是“主机:端口”。
     */
    protected long upstream(String name, String... targets) {
        return upstreams.add(UpstreamDomain.create(name, Arrays.stream(targets).map(Target::parse).toList()));
    }

    /**
     * 管理员名下、名为“测试站点”的站点,只有一条转发规则。返回编号。
     */
    protected long site(String domain, String path, long upstreamId) {
        return site("测试站点", ADMIN, List.of(domain), proxy(path, upstreamId));
    }

    /**
     * 站点及其域名和规则,有证书时强制 HTTPS,没有外部标识。返回编号,规则的编号用 sites.findById 读取。
     */
    protected long site(String name, long ownerId, List<String> domains, SiteRule... rules) {
        return sites.add(SiteDomain.create(name, ownerId, DomainName.parseAll(domains), true, List.of(rules), null));
    }

    /**
     * 给已经绑定到站点的域名保存一张 {@link #DIRECTORY} 签发的证书,计划在到期前 30 天续期。
     * 与刚签发时一样,证书还没有被 Kong 接受,需要已接受的再调用 certificates.confirmAll()。
     * 证书链和私钥只是占位的文字,不能解析。
     */
    protected void certificate(String domain, Instant expiresAt) {
        certificates.createMissing(null);
        certificates.saveIssued(new IssuedCertificate(domain, "CHAIN " + domain + "\n", "KEY " + domain + "\n"),
                DIRECTORY, expiresAt, expiresAt.minus(Duration.ofDays(30)));
        if (certificates.findChain(domain, DIRECTORY).isEmpty()) {
            throw new IllegalStateException("域名还没有绑定到站点,证书没有保存:" + domain);
        }
    }

    /**
     * 用户的 API Key,返回完整的密钥。expiresAt 为 null 表示不过期。这里不检查过期时间,可以直接保存已经过期的。
     */
    protected ApiKeySecret apiKey(long userId, String name, Instant expiresAt) {
        ApiKeySecret secret = ApiKeySecret.generate();
        apiKeys.add(ApiKeyDomain.builder().userId(userId).name(name).prefix(secret.prefix()).expiresAt(expiresAt)
                .enabled(true).build(), secret);
        return secret;
    }

    /**
     * 在全局、站点或规则上保存一个插件的设置(OVERRIDE)。config 与管理 API 接收的格式相同。
     */
    protected void plugin(PluginTarget target, String name, Map<String, ?> config) {
        plugins.save(PluginConfigDomain.builder().pluginName(name).target(target).mode(PluginMode.OVERRIDE)
                .config(PluginCatalog.get(name).parse(target.getScope(), config)).build());
    }

    protected int count(String table) {
        return jdbc.sql("select count(*) from " + table).query(Integer.class).single();
    }

    /**
     * 由数据库里现在的数据生成 kong.yml 的内容,读取和组合数据的方式与 application 的 ConfigPublisher 相同。
     */
    protected String kongConfig() {
        List<SiteDomain> allSites = sites.findAll();
        return KongConfigs.render(new ProxyConfiguration(upstreams.findAll(), allSites,
                pluginResolver.resolveAll(PluginSnapshot.of(plugins.findAll()), allSites),
                siteKeys.findAllWithSecret(), certificates.findAll(), adminHost));
    }

    /**
     * 像重启 manager 一样再执行一遍 schema.sql,然后换掉连接池里的连接。
     */
    protected void rerunSchema() throws SQLException {
        new ResourceDatabasePopulator(new ClassPathResource("schema.sql")).execute(dataSource);
        replaceConnections();
    }

    /**
     * 改表结构后调用。列变了以后,其他连接里已经在服务端准备好的查询,下次在事务里执行时报
     * cached plan must not change result type,之后用到这些连接的测试会偶尔失败。正在使用的连接在归还时关闭。
     */
    protected void replaceConnections() throws SQLException {
        dataSource.unwrap(HikariDataSource.class).getHikariPoolMXBean().softEvictConnections();
    }
}
