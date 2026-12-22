package com.fairylandfuture.gateway.application.testkit;

import com.fairylandfuture.gateway.application.contract.command.SiteCommand;
import com.fairylandfuture.gateway.application.contract.result.site.SiteResult;
import com.fairylandfuture.gateway.application.contract.result.upstream.UpstreamResult;
import com.fairylandfuture.gateway.application.contract.result.user.UserResult;
import com.fairylandfuture.gateway.application.contract.shared.CurrentUser;
import com.fairylandfuture.gateway.application.publish.ConfigPublisher;
import com.fairylandfuture.gateway.application.service.AdminHostInitializer;
import com.fairylandfuture.gateway.application.service.ApiKeyServiceApplication;
import com.fairylandfuture.gateway.application.service.AuditServiceApplication;
import com.fairylandfuture.gateway.application.service.AuthenticationServiceApplication;
import com.fairylandfuture.gateway.application.service.CertificateIssuer;
import com.fairylandfuture.gateway.application.service.CertificateServiceApplication;
import com.fairylandfuture.gateway.application.service.OverviewServiceApplication;
import com.fairylandfuture.gateway.application.service.PluginServiceApplication;
import com.fairylandfuture.gateway.application.service.ReleaseServiceApplication;
import com.fairylandfuture.gateway.application.service.SearchServiceApplication;
import com.fairylandfuture.gateway.application.service.ServiceInternals;
import com.fairylandfuture.gateway.application.service.SiteHostServiceApplication;
import com.fairylandfuture.gateway.application.service.SiteKeyServiceApplication;
import com.fairylandfuture.gateway.application.service.SiteServiceApplication;
import com.fairylandfuture.gateway.application.service.SystemServiceApplication;
import com.fairylandfuture.gateway.application.service.UpstreamServiceApplication;
import com.fairylandfuture.gateway.application.service.UserServiceApplication;
import com.fairylandfuture.gateway.common.enums.UserRole;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.RulePlugins;
import com.fairylandfuture.gateway.domain.model.proxy.valueobject.ProxyConfiguration;
import com.fairylandfuture.gateway.domain.model.site.SiteDomain;
import com.fairylandfuture.gateway.domain.model.site.valueobject.AdminHost;
import com.fairylandfuture.gateway.domain.model.site.valueobject.SiteRule;
import com.fairylandfuture.gateway.domain.model.user.UserDomain;
import com.fairylandfuture.gateway.domain.model.user.valueobject.BuiltInKey;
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
import com.fairylandfuture.gateway.domain.service.CertificateRetention;
import com.fairylandfuture.gateway.domain.service.DnsPolicy;
import com.fairylandfuture.gateway.domain.service.DomainQuota;
import com.fairylandfuture.gateway.domain.service.PluginChangePolicy;
import com.fairylandfuture.gateway.domain.service.PluginResolver;
import com.fairylandfuture.gateway.domain.service.RetentionPolicy;
import com.fairylandfuture.gateway.domain.service.TargetPolicy;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/**
 * 不启动 Spring、不用数据库和 HTTP 的 manager:gateway-application 的全部服务,接在内存里的仓储和外部系统的替身上。
 * 每个测试新建一个,互不影响:
 * <pre>{@code
 * class SiteKeyTest {
 *
 *     private final GatewayFixture gateway = new GatewayFixture();
 *
 *     @Test
 *     void keyReachesKong() {
 *         gateway.createUpstream("web", "web:80");
 *         gateway.createSite("a.example.com", "/", "web");
 *
 *         CreatedSiteKey created = gateway.siteKeyService.create(1, "ci");
 *
 *         assertThat(gateway.configuration().getAccessKeys()).singleElement()
 *                 .satisfies(key -> assertThat(key.getSecret().getValue()).isEqualTo(created.getKey()));
 *     }
 * }
 * }</pre>
 * <ul>
 *     <li><b>调用用例</b>:直接调用各个 xxxService。调用方用 {@link #admin}(内置管理员)或 {@link #createUser} 的返回值,
 *     命令对象用 {@link Commands} 里的简写。</li>
 *     <li><b>断言结果</b>:用例的返回值,或抛出的 DomainException 的 type、code 和 details。HTTP 状态码和 JSON 的格式
 *     属于 gateway-interfaces,不在这里断言。</li>
 *     <li><b>断言保存的数据</b>:{@link #sites}、{@link #plugins} 等仓储返回领域对象;{@link #database} 的各张表是原始的行,
 *     相当于以前的 jdbc.sql,可以读也可以直接改,例如 {@code gateway.database.certificate(domain).nextAttemptAt = Instant.now()}。
 *     SQL、加密和表结构属于 gateway-infrastructure。</li>
 *     <li><b>断言下发给 Kong 的配置</b>:{@link #configuration()} 是 Kong 当前加载的配置,{@link #pluginsOf} 是其中一条规则
 *     生效的插件;{@code proxy.loads()} 是加载的次数,{@code proxy.loadedText()} 用来比较配置变了没有。
 *     kong.yml 的文字由 gateway-infrastructure 的 KongConfigRenderer 生成,不在这里断言。</li>
 *     <li><b>让外部系统出错</b>:{@code proxy.mode = Mode.UNAVAILABLE}、{@code proxy.rejectIf = hasChain(chain)}、
 *     {@code authority.unreachable.add(domain)}、{@code resolver.resolvesTo(domain, ip)}、
 *     {@code storage.failActivate = true}、{@code transaction.failNextCommit(e)}。</li>
 *     <li><b>修改设置</b>:构造时传入,例如
 *     {@code new GatewayFixture(settings -> settings.adminDomain("admin.example.com").maxDomains(3))}。
 *     要在已有的数据上换一组设置,用 {@link #restart(Consumer)},相当于修改 .env 后重启 manager。</li>
 *     <li><b>启动时执行的方法</b>不会自动执行:需要时调用 {@link #start()},或者单独调用其中一个。
 *     定时任务也一样:{@code certificateIssuer.runOnce()}、{@link #reconcile()}、{@code certificateService.purgeRetained()}。</li>
 *     <li><b>时间</b>:没有假的时钟,应用层直接用 Instant.now()。要让时间“过去”,改行里的时间字段。</li>
 *     <li><b>并发</b>:仓储的调用和事务依次执行,可以从多个线程调用用例。见 {@link MemoryDatabase} 和 {@link MemoryTransaction}。</li>
 * </ul>
 * PluginSettings 只在 application.service 包内可见,这里没有它的字段。测试要直接调用它时,
 * 用 {@code new PluginSettings(gateway.plugins)},它没有自己的状态。
 */
public final class GatewayFixture {

    /**
     * 内置管理员的密钥,用于 {@link #authenticationService}。
     */
    public static final String ADMIN_KEY = "test-admin-key-0123456789-0123456789";

    public final MemoryDatabase database;
    public final MemoryTransaction transaction;

    public final UserRepository users;
    public final ApiKeyRepository apiKeys;
    public final UpstreamRepository upstreams;
    public final SiteRepository sites;
    public final SiteKeyRepository siteKeys;
    public final PluginRepository plugins;
    public final CertificateRepository certificates;
    public final ChallengeRepository challenges;
    public final AcmeAccountRepository acmeAccounts;
    public final ReleaseRepository releases;
    public final AuditLogRepository auditLogs;

    public final FakeProxyServer proxy;
    public final FakeCertificateAuthority authority;
    public final FakeDomainResolver resolver;
    public final FakeReleaseStorage storage;
    public final FakeChangeLock lock;
    public final MemoryDeferredConstraints constraints;
    public final RecordingAuditNotes audit;

    public final AdminHost adminHost;
    public final BuiltInKey builtInKey;
    public final TargetPolicy targetPolicy;
    public final DomainQuota quota;
    public final DnsPolicy dnsPolicy;
    public final CertificateRetention certificateRetention;
    public final RetentionPolicy retentionPolicy;
    public final PluginResolver pluginResolver;
    public final PluginChangePolicy pluginChangePolicy;

    public final ConfigPublisher publisher;
    public final UserServiceApplication userService;
    public final ApiKeyServiceApplication apiKeyService;
    public final AuthenticationServiceApplication authenticationService;
    public final AuditServiceApplication auditService;
    public final UpstreamServiceApplication upstreamService;
    public final SiteServiceApplication siteService;
    public final SiteHostServiceApplication siteHostService;
    public final SiteKeyServiceApplication siteKeyService;
    public final PluginServiceApplication pluginService;
    public final CertificateServiceApplication certificateService;
    public final CertificateIssuer certificateIssuer;
    public final ReleaseServiceApplication releaseService;
    public final SearchServiceApplication searchService;
    public final OverviewServiceApplication overviewService;
    public final SystemServiceApplication systemService;
    public final AdminHostInitializer adminHostInitializer;

    /**
     * 内置管理员,users 里编号 1 的那一行。
     */
    public final CurrentUser admin = new CurrentUser(UserDomain.BUILT_IN_ID, "admin", UserRole.ADMIN, null);

    private final Settings settings;

    /**
     * 默认的设置:没有管理域名,不检查域名解析,其他与 application.yml 的默认值相同。
     */
    public GatewayFixture() {
        this(new Settings(), null);
    }

    public GatewayFixture(Consumer<Settings> customizer) {
        this(new Settings().with(customizer), null);
    }

    /**
     * previous 不为 null 时沿用它的数据和外部系统,只按新的设置重新创建领域对象和服务。
     */
    private GatewayFixture(Settings settings, GatewayFixture previous) {
        this.settings = settings;
        boolean fresh = previous == null;
        database = fresh ? new MemoryDatabase() : previous.database;
        transaction = fresh ? new MemoryTransaction(database) : previous.transaction;
        proxy = fresh ? new FakeProxyServer() : previous.proxy;
        authority = fresh ? new FakeCertificateAuthority() : previous.authority;
        resolver = fresh ? new FakeDomainResolver() : previous.resolver;
        storage = fresh ? new FakeReleaseStorage() : previous.storage;
        lock = fresh ? new FakeChangeLock() : previous.lock;
        constraints = fresh ? new MemoryDeferredConstraints(database) : previous.constraints;
        audit = fresh ? new RecordingAuditNotes() : previous.audit;

        users = database.guard(UserRepository.class, new MemoryUserRepository(database));
        apiKeys = database.guard(ApiKeyRepository.class, new MemoryApiKeyRepository(database));
        upstreams = database.guard(UpstreamRepository.class, new MemoryUpstreamRepository(database));
        sites = database.guard(SiteRepository.class, new MemorySiteRepository(database));
        siteKeys = database.guard(SiteKeyRepository.class, new MemorySiteKeyRepository(database));
        plugins = database.guard(PluginRepository.class, new MemoryPluginRepository(database));
        certificates = database.guard(CertificateRepository.class, new MemoryCertificateRepository(database));
        challenges = database.guard(ChallengeRepository.class, new MemoryChallengeRepository(database));
        acmeAccounts = database.guard(AcmeAccountRepository.class, new MemoryAcmeAccountRepository(database));
        releases = database.guard(ReleaseRepository.class, new MemoryReleaseRepository(database));
        auditLogs = database.guard(AuditLogRepository.class, new MemoryAuditLogRepository(database));

        // 与 gateway-infrastructure 的 DomainConfiguration 相同
        targetPolicy = new TargetPolicy(settings.reservedHosts, settings.controlSubnet);
        adminHost = new AdminHost(settings.adminDomain, settings.adminAllow, settings.webUrl);
        builtInKey = new BuiltInKey(settings.adminKey);
        quota = new DomainQuota(settings.maxDomains);
        dnsPolicy = new DnsPolicy(settings.publicIps);
        certificateRetention = new CertificateRetention(settings.retainRemoved);
        retentionPolicy = new RetentionPolicy(settings.releaseKeep);
        pluginResolver = new PluginResolver();
        pluginChangePolicy = new PluginChangePolicy();

        publisher = new ConfigPublisher(transaction, lock, constraints, upstreams, sites, siteKeys, certificates,
                plugins, pluginResolver, adminHost, proxy);
        userService = new UserServiceApplication(users, audit);
        apiKeyService = new ApiKeyServiceApplication(apiKeys, audit);
        authenticationService = new AuthenticationServiceApplication(apiKeys, users, builtInKey);
        auditService = new AuditServiceApplication(auditLogs);
        upstreamService = new UpstreamServiceApplication(upstreams, targetPolicy, publisher, audit);
        siteService = new SiteServiceApplication(sites, upstreams, users, storage, publisher, adminHost, certificates,
                plugins, ServiceInternals.pluginSettings(plugins), quota, certificateRetention, audit);
        siteHostService = new SiteHostServiceApplication(sites, plugins, certificates, publisher, adminHost, quota,
                certificateRetention, audit);
        siteKeyService = new SiteKeyServiceApplication(siteKeys, sites, publisher, audit);
        pluginService = new PluginServiceApplication(plugins, sites, publisher, pluginResolver, pluginChangePolicy,
                audit);
        certificateService = new CertificateServiceApplication(certificates, challenges, adminHost, sites,
                certificateRetention);
        certificateIssuer = new CertificateIssuer(certificates, authority, publisher, adminHost, dnsPolicy, resolver);
        releaseService = new ReleaseServiceApplication(transaction, releases, sites, storage, retentionPolicy, audit);
        searchService = new SearchServiceApplication(sites, upstreams, users);
        overviewService = new OverviewServiceApplication(sites, upstreams, certificates);
        systemService = new SystemServiceApplication(publisher, certificateService, adminHost, authority);
        adminHostInitializer = new AdminHostInitializer(adminHost, sites, certificates);
    }

    /**
     * 相当于修改 .env 后重启 manager:数据、Kong、证书机构和站点目录都保持原样,领域对象和服务按新的设置重新创建。
     * changes 在现在的设置上修改。返回新的夹具,原来的不要再用。启动时执行的方法仍然要自己调用,见 {@link #start()}。
     */
    public GatewayFixture restart(Consumer<Settings> changes) {
        return new GatewayFixture(settings.copy().with(changes), this);
    }

    /**
     * 设置不变的重启。
     */
    public GatewayFixture restart() {
        return restart(changes -> {
        });
    }

    /**
     * 按 Spring 启动时的顺序执行各个服务启动时的方法:CertificateIssuer 的 @PostConstruct、
     * AdminHostInitializer(ApplicationRunner)、ReleaseServiceApplication.restoreAll(ApplicationReadyEvent)。
     * 管理域名被站点占用时 AdminHostInitializer 抛出异常,与真实的启动失败相同。
     */
    public GatewayFixture start() {
        ServiceInternals.logStatus(certificateIssuer);
        adminHostInitializer.run(null);
        releaseService.restoreAll();
        return this;
    }

    /**
     * 创建普通用户,返回以他的身份调用用例时用的调用方。
     */
    public CurrentUser createUser(String name) {
        return createUser(name, UserRole.USER);
    }

    public CurrentUser createUser(String name, UserRole role) {
        UserResult user = userService.create(name, role);
        return new CurrentUser(user.getId(), user.getName(), user.getRole(), null);
    }

    /**
     * targets 的格式是“主机:端口”。
     */
    public UpstreamResult createUpstream(String name, String... targets) {
        return upstreamService.create(name, List.of(targets));
    }

    /**
     * 由管理员创建只有一个域名、一条 PROXY 规则的站点,名称是“测试站点”。upstream 要先创建。
     */
    public SiteResult createSite(String domain, String path, String upstream) {
        return createSite(Commands.site(domain, Commands.proxy(path, upstream)).build());
    }

    /**
     * 由管理员创建站点。
     */
    public SiteResult createSite(SiteCommand command) {
        return siteService.create(admin, command);
    }

    /**
     * Kong 当前加载的配置。还没有加载过时断言失败。
     */
    public ProxyConfiguration configuration() {
        return proxy.loaded();
    }

    /**
     * Kong 当前的配置里的一个站点。
     */
    public SiteDomain configuredSite(long siteId) {
        return configuration().getSites().stream().filter(site -> site.getId() == siteId).findFirst()
                .orElseThrow(() -> new AssertionError("Kong 当前的配置里没有站点 " + siteId));
    }

    /**
     * Kong 当前的配置里,一条规则最终生效的插件。
     */
    public RulePlugins pluginsOf(long ruleId) {
        ProxyConfiguration configuration = configuration();
        SiteRule rule = configuration.getSites().stream().flatMap(site -> site.getRules().stream())
                .filter(candidate -> candidate.getId() == ruleId).findFirst()
                .orElseThrow(() -> new AssertionError("Kong 当前的配置里没有规则 " + ruleId));
        return configuration.pluginsOf(rule);
    }

    /**
     * 定时任务:让 Kong 和 kong.yml 与数据一致。
     */
    public void reconcile() {
        publisher.reconcile();
    }

    /**
     * .env 里的设置。没有列出的(主密钥、Kong 的地址、站点目录、上传的限制等)只有 gateway-infrastructure 使用。
     */
    public static final class Settings {

        private String adminKey = ADMIN_KEY;
        private String adminDomain;
        private List<String> adminAllow = List.of();
        private String webUrl;
        private List<String> publicIps = List.of();
        private int maxDomains = 1000;
        private Set<String> reservedHosts = Set.of("kong", "manager", "static", "postgres", "admin-web");
        private String controlSubnet = "172.30.0.0/24";
        private Duration retainRemoved = Duration.ofDays(7);
        private int releaseKeep = 5;

        private Settings() {
        }

        /**
         * GATEWAY_ADMIN_KEY。
         */
        public Settings adminKey(String key) {
            this.adminKey = key;
            return this;
        }

        /**
         * GATEWAY_ADMIN_DOMAIN 和 GATEWAY_ADMIN_ALLOW。domain 为 null 表示取消管理域名,allow 不传表示不限制 IP。
         */
        public Settings adminDomain(String domain, String... allow) {
            this.adminDomain = domain;
            this.adminAllow = List.of(allow);
            return this;
        }

        /**
         * GATEWAY_WEB_URL:单独部署的管理前端。
         */
        public Settings webUrl(String url) {
            this.webUrl = url;
            return this;
        }

        /**
         * GATEWAY_PUBLIC_IPS。设置后,域名解析到这些 IP 时才申请证书,解析结果用 resolver.resolvesTo 指定。
         */
        public Settings publicIps(String... ips) {
            this.publicIps = List.of(ips);
            return this;
        }

        /**
         * SITE_MAX_DOMAINS:单个站点最多绑定的域名数。
         */
        public Settings maxDomains(int max) {
            this.maxDomains = max;
            return this;
        }

        /**
         * 不允许登记为后端的主机名和网段。
         */
        public Settings reservedTargets(Set<String> hosts, String controlSubnet) {
            this.reservedHosts = Set.copyOf(hosts);
            this.controlSubnet = controlSubnet;
            return this;
        }

        /**
         * CERTIFICATE_RETENTION:域名移除后证书保留多久。
         */
        public Settings retainRemoved(Duration period) {
            this.retainRemoved = period;
            return this;
        }

        /**
         * RELEASE_KEEP:每个站点保留的版本数。
         */
        public Settings releaseKeep(int keep) {
            this.releaseKeep = keep;
            return this;
        }

        private Settings with(Consumer<Settings> changes) {
            changes.accept(this);
            return this;
        }

        private Settings copy() {
            Settings copy = new Settings();
            copy.adminKey = adminKey;
            copy.adminDomain = adminDomain;
            copy.adminAllow = adminAllow;
            copy.webUrl = webUrl;
            copy.publicIps = publicIps;
            copy.maxDomains = maxDomains;
            copy.reservedHosts = reservedHosts;
            copy.controlSubnet = controlSubnet;
            copy.retainRemoved = retainRemoved;
            copy.releaseKeep = releaseKeep;
            return copy;
        }
    }
}
