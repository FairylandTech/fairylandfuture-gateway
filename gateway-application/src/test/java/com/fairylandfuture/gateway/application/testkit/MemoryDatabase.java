package com.fairylandfuture.gateway.application.testkit;

import com.fairylandfuture.gateway.application.testkit.Rows.AcmeAccountRow;
import com.fairylandfuture.gateway.application.testkit.Rows.AcmeChallengeRow;
import com.fairylandfuture.gateway.application.testkit.Rows.ApiKeyRow;
import com.fairylandfuture.gateway.application.testkit.Rows.AuditLogRow;
import com.fairylandfuture.gateway.application.testkit.Rows.CertificateRow;
import com.fairylandfuture.gateway.application.testkit.Rows.PluginConfigRow;
import com.fairylandfuture.gateway.application.testkit.Rows.ReleaseRow;
import com.fairylandfuture.gateway.application.testkit.Rows.RetainedCertificateRow;
import com.fairylandfuture.gateway.application.testkit.Rows.SiteDomainRow;
import com.fairylandfuture.gateway.application.testkit.Rows.SiteKeyRow;
import com.fairylandfuture.gateway.application.testkit.Rows.SiteRow;
import com.fairylandfuture.gateway.application.testkit.Rows.SiteRuleRow;
import com.fairylandfuture.gateway.application.testkit.Rows.UpstreamRow;
import com.fairylandfuture.gateway.application.testkit.Rows.UserRow;
import com.fairylandfuture.gateway.common.enums.PluginScope;
import com.fairylandfuture.gateway.common.enums.SiteRuleType;
import com.fairylandfuture.gateway.common.enums.UserRole;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.InvalidDataAccessResourceUsageException;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import java.util.stream.Stream;

import static com.fairylandfuture.gateway.application.testkit.Table.key;

/**
 * 代替 Postgres 的内存数据。表、唯一约束、外键、级联删除和检查约束与 schema.sql 一致,
 * 一开始只有内置管理员(users 的编号 1)。
 * <p>
 * 测试用各张表直接查看和修改数据,相当于以前的 {@code jdbc.sql(...)}:
 * <pre>{@code
 * assertThat(gateway.database.pluginConfigs.size()).isZero();
 * gateway.database.certificate("a.example.com").nextAttemptAt = Instant.now();
 * }</pre>
 * 与 Postgres 相同的细节:编号从 1 自增,失败的插入、回滚的事务和 on conflict 遇到的已有记录都会用掉编号;
 * 事务里的 now() 是事务开始的时间;空的列表拼出 in () 时报错。
 * <p>
 * 与 Postgres 不同:仓储的每次调用和整个事务都持有同一把锁,多个线程的修改依次执行,
 * 一个线程的事务没有结束时,其他线程的查询也要等待,而不是读到事务开始前的数据。
 * 测试直接读写表时不加锁,有其他线程在修改时要先等它们结束。
 */
public final class MemoryDatabase {

    public final Table<UserRow> users = new Table<>("users", this::now);
    public final Table<ApiKeyRow> apiKeys = new Table<>("api_keys", this::now);
    public final Table<UpstreamRow> upstreams = new Table<>("upstreams", this::now);
    public final Table<SiteRow> sites = new Table<>("sites", this::now);
    public final Table<SiteDomainRow> siteDomains = new Table<>("site_domains", this::now);
    public final Table<SiteRuleRow> siteRules = new Table<>("site_rules", this::now);
    public final Table<ReleaseRow> releases = new Table<>("releases", this::now);
    public final Table<CertificateRow> certificates = new Table<>("certificates", this::now);
    public final Table<RetainedCertificateRow> retainedCertificates = new Table<>("retained_certificates", this::now);
    public final Table<AcmeAccountRow> acmeAccounts = new Table<>("acme_accounts", this::now);
    public final Table<AcmeChallengeRow> acmeChallenges = new Table<>("acme_challenges", this::now);
    public final Table<AuditLogRow> auditLogs = new Table<>("audit_logs", this::now);
    public final Table<SiteKeyRow> siteKeys = new Table<>("site_keys", this::now);
    public final Table<PluginConfigRow> pluginConfigs = new Table<>("plugin_configs", this::now);

    private final List<Table<?>> tables = List.of(users, apiKeys, upstreams, sites, siteDomains, siteRules, releases,
            certificates, retainedCertificates, acmeAccounts, acmeChallenges, auditLogs, siteKeys, pluginConfigs);
    private final ReentrantLock lock = new ReentrantLock();
    private volatile Instant transactionTime;

    MemoryDatabase() {
        defineUsers();
        defineUpstreams();
        defineSites();
        defineCertificates();
        definePlugins();
        UserRow admin = new UserRow();
        admin.name = "admin";
        admin.role = UserRole.ADMIN;
        users.insert(admin);
    }

    private static boolean allOrNone(Object... columns) {
        long present = Stream.of(columns).filter(Objects::nonNull).count();
        return present == 0 || present == columns.length;
    }

    private void defineUsers() {
        users.unique("users_name_key", user -> user.name);
        users.restrictDelete(user -> {
            if (sites.exists(site -> site.ownerId == user.id)) {
                throw new DataIntegrityViolationException("sites_owner_id_fkey:用户 " + user.id + " 名下还有站点");
            }
        });
        users.cascadeDelete(user -> {
            apiKeys.delete(key -> key.userId == user.id);
            retainedCertificates.delete(retained -> retained.ownerId == user.id);
        });
        apiKeys.unique("api_keys_hash_key", key -> HexFormat.of().formatHex(key.hash));
        apiKeys.check("api_keys_user_id_fkey", key -> users.exists(user -> user.id == key.userId));
    }

    private void defineUpstreams() {
        upstreams.unique("upstreams_name_key", upstream -> upstream.name);
        upstreams.check("upstream_targets_port_check", upstream -> upstream.targets.stream()
                .allMatch(target -> target.getPort() >= 1 && target.getPort() <= 65535));
        upstreams.restrictDelete(upstream -> {
            if (siteRules.exists(rule -> Objects.equals(rule.upstreamId, upstream.id))) {
                throw new DataIntegrityViolationException("site_rules_upstream_id_fkey:后端 " + upstream.id + " 还在使用");
            }
        });
    }

    private void defineSites() {
        sites.unique("sites_owner_id_external_ref_idx", site -> key(site.ownerId, site.externalRef));
        sites.check("sites_owner_id_fkey", site -> users.exists(user -> user.id == site.ownerId));
        sites.cascadeDelete(site -> {
            siteDomains.delete(domain -> domain.siteId == site.id);
            siteRules.delete(rule -> rule.siteId == site.id);
            pluginConfigs.delete(config -> Objects.equals(config.siteId, site.id));
            releases.delete(release -> release.siteId == site.id);
            siteKeys.delete(siteKey -> siteKey.siteId == site.id);
        });

        siteDomains.unique("site_domains_domain_key", domain -> domain.domain);
        siteDomains.check("site_domains_site_id_fkey", domain -> sites.exists(site -> site.id == domain.siteId));
        siteDomains.cascadeDelete(domain -> certificates.delete(
                certificate -> domain.domain.equals(certificate.siteDomain)));

        // (site_id, position) 和 (site_id, path) 的唯一约束在提交时才检查,见 checkDeferredConstraints
        siteRules.check("site_rules_site_id_fkey", rule -> sites.exists(site -> site.id == rule.siteId));
        siteRules.check("site_rules_upstream_id_fkey", rule -> rule.upstreamId == null
                || upstreams.exists(upstream -> upstream.id == rule.upstreamId));
        siteRules.check("site_rules_type_check", rule -> rule.type == SiteRuleType.PROXY
                ? rule.upstreamId != null && !rule.spaFallback : rule.upstreamId == null && !rule.websocket);
        siteRules.check("site_rules_read_timeout_check", rule -> rule.readTimeout == null
                || rule.type == SiteRuleType.PROXY && rule.readTimeout >= 1 && rule.readTimeout <= 3600);
        siteRules.check("site_rules_strip_prefix_check", rule -> rule.type == SiteRuleType.STATIC || !rule.stripPrefix);
        siteRules.cascadeDelete(rule -> pluginConfigs.delete(config -> Objects.equals(config.siteId, rule.siteId)
                && Objects.equals(config.ruleId, rule.id)));

        releases.unique("releases_site_id_number_key", release -> key(release.siteId, release.number));
        releases.check("releases_site_id_fkey", release -> sites.exists(site -> site.id == release.siteId));
        siteKeys.check("site_keys_site_id_fkey", siteKey -> sites.exists(site -> site.id == siteKey.siteId));
    }

    private void defineCertificates() {
        certificates.unique("certificates_domain_key", certificate -> certificate.domain);
        certificates.check("certificates_site_domain_fkey", certificate -> certificate.siteDomain == null
                || siteDomains.exists(domain -> domain.domain.equals(certificate.siteDomain)));
        certificates.check("certificates_site_domain_check", certificate -> certificate.siteDomain == null
                || certificate.siteDomain.equals(certificate.domain));
        certificates.check("certificates_check", certificate -> allOrNone(certificate.directory, certificate.chain,
                certificate.privateKey, certificate.expiresAt));
        certificates.check("certificates_unconfirmed_check", certificate -> allOrNone(certificate.previousDirectory,
                certificate.previousChain, certificate.previousPrivateKey, certificate.previousExpiresAt)
                && (certificate.unconfirmed || certificate.previousChain == null)
                && (!certificate.unconfirmed || certificate.chain != null));

        retainedCertificates.unique("retained_certificates_owner_id_domain_key",
                retained -> key(retained.ownerId, retained.domain));
        retainedCertificates.check("retained_certificates_owner_id_fkey",
                retained -> users.exists(user -> user.id == retained.ownerId));

        acmeAccounts.unique("acme_accounts_directory_key", account -> account.directory);
        acmeChallenges.unique("acme_challenges_token_key", challenge -> challenge.token);
    }

    private void definePlugins() {
        pluginConfigs.unique("plugin_configs_global_idx",
                config -> config.scope == PluginScope.GLOBAL ? config.pluginName : null);
        pluginConfigs.unique("plugin_configs_site_idx",
                config -> config.scope == PluginScope.SITE ? key(config.siteId, config.pluginName) : null);
        pluginConfigs.unique("plugin_configs_rule_idx", config -> config.scope == PluginScope.RULE
                ? key(config.siteId, config.ruleId, config.pluginName) : null);
        pluginConfigs.check("plugin_configs_site_id_fkey", config -> config.siteId == null
                || sites.exists(site -> site.id == config.siteId));
        pluginConfigs.check("plugin_configs_rule_fkey", config -> config.siteId == null || config.ruleId == null
                || siteRules.exists(rule -> rule.id == config.ruleId && rule.siteId == config.siteId));
        pluginConfigs.check("plugin_configs_scope_check", config -> switch (config.scope) {
            case GLOBAL -> config.siteId == null && config.ruleId == null;
            case SITE -> config.siteId != null && config.ruleId == null && !config.enforced;
            case RULE -> config.siteId != null && config.ruleId != null && !config.enforced;
        });
        pluginConfigs.check("plugin_configs_mode_check", config -> switch (config.mode) {
            case OVERRIDE -> config.config != null;
            case DISABLED -> config.config == null && config.scope != PluginScope.GLOBAL;
            case INHERIT -> false;
        });
    }

    /**
     * 与 Postgres 的 now() 相同:在事务里是事务开始的时间,同一个事务里写入的时间都相等;不在事务里时是现在。
     */
    public Instant now() {
        Instant started = transactionTime;
        return started != null ? started : Instant.now();
    }

    /**
     * 真实的仓储用空的列表拼出 in () 时,Postgres 报语法错误(BadSqlGrammarException,它是这个异常的子类)。
     * 这里同样拒绝,免得只在内存里能通过。
     */
    static void requireNotEmpty(List<?> values, String statement) {
        if (values.isEmpty()) {
            throw new InvalidDataAccessResourceUsageException(statement + " 的列表为空,真实的语句是 in (),语法错误");
        }
    }

    /**
     * 站点的规则,按顺序。
     */
    public List<SiteRuleRow> rulesOf(long siteId) {
        return siteRules.stream().filter(rule -> rule.siteId == siteId)
                .sorted(Comparator.comparingInt(rule -> rule.position)).toList();
    }

    /**
     * 站点的域名,按顺序。
     */
    public List<SiteDomainRow> domainsOf(long siteId) {
        return siteDomains.stream().filter(domain -> domain.siteId == siteId)
                .sorted(Comparator.comparingInt(domain -> domain.position)).toList();
    }

    public CertificateRow certificate(String domain) {
        return certificates.find(certificate -> certificate.domain.equals(domain))
                .orElseThrow(() -> new AssertionError("没有这个域名的证书记录:" + domain));
    }

    /**
     * site_rules 上提交时才检查的两个唯一约束。事务提交时,以及 {@link MemoryDeferredConstraints#check} 调用。
     */
    public void checkDeferredConstraints() {
        checkDeferredUnique("site_rules_site_id_position_key", rule -> List.of(rule.siteId, rule.position));
        checkDeferredUnique("site_rules_site_id_path_key", rule -> List.of(rule.siteId, rule.path));
    }

    private void checkDeferredUnique(String constraint, Function<SiteRuleRow, Object> key) {
        Set<Object> seen = new HashSet<>();
        for (SiteRuleRow rule : siteRules.rows()) {
            if (!seen.add(key.apply(rule))) {
                throw new DuplicateKeyException("site_rules 违反唯一约束 " + constraint + ":" + key.apply(rule));
            }
        }
    }

    /**
     * 让仓储的每次调用都先取得锁,多个线程同时调用时依次执行。
     */
    <T> T guard(Class<T> type, T repository) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
            lock.lock();
            try {
                return method.invoke(repository, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            } finally {
                lock.unlock();
            }
        }));
    }

    void lock() {
        lock.lock();
    }

    void unlock() {
        lock.unlock();
    }

    /**
     * 最外层的事务开始和结束时调用,要先取得锁。
     */
    void transactionStarted() {
        transactionTime = Instant.now();
    }

    void transactionEnded() {
        transactionTime = null;
    }

    /**
     * 记下全部表现在的内容,返回的操作把它们恢复成现在的样子。
     */
    Runnable snapshot() {
        List<Runnable> restores = tables.stream().map(Table::snapshot).toList();
        return () -> restores.forEach(Runnable::run);
    }
}
