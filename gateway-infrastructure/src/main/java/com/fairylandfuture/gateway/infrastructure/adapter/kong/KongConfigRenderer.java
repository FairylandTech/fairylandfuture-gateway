package com.fairylandfuture.gateway.infrastructure.adapter.kong;

import com.fairylandfuture.gateway.domain.model.certificate.valueobject.IssuedCertificate;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.CorsConfig;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.IpAccess;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.RateLimit;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.RequestSizeConfig;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.RulePlugins;
import com.fairylandfuture.gateway.domain.model.proxy.valueobject.ProxyConfiguration;
import com.fairylandfuture.gateway.domain.model.site.SiteDomain;
import com.fairylandfuture.gateway.domain.model.site.valueobject.AdminHost;
import com.fairylandfuture.gateway.domain.model.site.valueobject.DomainName;
import com.fairylandfuture.gateway.domain.model.site.valueobject.RulePath;
import com.fairylandfuture.gateway.domain.model.site.valueobject.SiteAccessKey;
import com.fairylandfuture.gateway.domain.model.site.valueobject.SiteRule;
import com.fairylandfuture.gateway.domain.model.upstream.UpstreamDomain;
import org.springframework.stereotype.Component;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.Yaml;

import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.stream.Collectors;

/**
 * 由业务数据生成完整的 kong.yml。
 * 相同的输入必须得到完全相同的文本,因为要用 MD5 判断 Kong 的配置是否一致。
 */
@Component
class KongConfigRenderer {

    /**
     * 没有任何后端、站点和证书时生成的配置。
     */
    static final String EMPTY = "_format_version: '3.0'\n";

    private static final int CONNECT_TIMEOUT = 5_000;
    private static final int TIMEOUT = 60_000;
    private static final int WEBSOCKET_TIMEOUT = 3_600_000;
    /**
     * 上传大的 zip 后,解压可能需要几分钟。
     */
    private static final int ADMIN_TIMEOUT = 600_000;
    private static final String MANAGER_URL = "http://manager:8080";

    /**
     * 访客用这个请求头带上访问密钥。
     */
    private static final String KEY_HEADER = "X-API-Key";

    private static String upstreamName(long id) {
        return "up-" + id;
    }

    /**
     * 规则的服务名,跳转服务和路由的名称都以它开头。按规则的编号命名,调整顺序、修改路径时不变:
     * 服务名变了,Kong 会当作新的服务,限流计数清零。
     */
    private static String serviceName(SiteDomain site, SiteRule rule) {
        if (rule.getId() == null) {
            throw new IllegalStateException("规则还没有保存:站点 " + site.getId() + " 的 " + rule.getPath());
        }
        return "site-" + site.getId() + "-r" + rule.getId();
    }

    /**
     * 站点的密钥都属于这个组,规则只接受自己站点的组。只验证密钥的话,其他站点的密钥也能通过。
     */
    private static String keyGroup(long siteId) {
        return "site-" + siteId;
    }

    /**
     * 不能用 Map.of 放多个键,它的顺序每次启动都可能不同。
     */
    private static Map<String, Object> plugin(String name, Map<String, Object> config) {
        Map<String, Object> plugin = new LinkedHashMap<>();
        plugin.put("name", name);
        plugin.put("config", config);
        return plugin;
    }

    String render(ProxyConfiguration configuration) {
        List<UpstreamDomain> upstreams = configuration.getUpstreams();
        List<SiteDomain> sites = configuration.getSites();
        List<IssuedCertificate> certificates = configuration.getCertificates();
        AdminHost adminDomain = configuration.getAdminDomain();
        String admin = adminDomain.getName().map(DomainName::getValue).orElse(null);
        Set<String> secured = certificates.stream().map(IssuedCertificate::getDomain).collect(Collectors.toSet());
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("_format_version", "3.0");
        if (!upstreams.isEmpty()) {
            config.put("upstreams", upstreams.stream().map(this::upstream).toList());
        }
        List<Object> services = new ArrayList<>();
        List<String> domains = new ArrayList<>(sites.stream()
                .flatMap(site -> site.getDomains().stream()).map(DomainName::getValue).toList());
        if (admin != null) {
            domains.add(admin);
        }
        if (!domains.isEmpty()) {
            services.add(acmeChallenge(domains));
        }
        // 没有证书时不开放,否则密钥会以明文传输
        if (admin != null && secured.contains(admin)) {
            addAdminServices(services, admin, adminDomain);
        }
        for (SiteDomain site : sites) {
            if (site.getDomains().isEmpty()) {
                continue; // 没有域名的路由会匹配所有请求
            }
            for (SiteRule rule : site.getRules()) {
                addServices(services, site, rule, configuration.pluginsOf(rule), secured);
            }
        }
        if (!services.isEmpty()) {
            config.put("services", services);
        }
        if (!configuration.getAccessKeys().isEmpty()) {
            config.put("consumers", configuration.getAccessKeys().stream().map(this::consumer).toList());
        }
        if (!certificates.isEmpty()) {
            config.put("certificates", certificates.stream().map(this::certificate).toList());
        }
        DumperOptions options = new DumperOptions();
        options.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
        options.setSplitLines(false);
        options.setLineBreak(DumperOptions.LineBreak.UNIX);
        return new Yaml(options).dump(config);
    }

    private Map<String, Object> upstream(UpstreamDomain upstream) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("name", upstreamName(upstream.getId()));
        map.put("targets", upstream.getTargets().stream().map(target -> Map.of("target", target.toString())).toList());
        return map;
    }

    /**
     * 一条规则的服务。路径按完整的路径段匹配:/auth 匹配 /auth 和 /auth/…,不匹配 /authorize。
     * 同一站点里还有只差末尾 / 的规则时,各自只匹配自己的写法。
     */
    private void addServices(List<Object> services, SiteDomain site, SiteRule rule, RulePlugins plugins,
                             Set<String> secured) {
        String name = serviceName(site, rule);
        RulePath path = rule.getPath();
        boolean stripped = rule.isStripPrefix() && !path.isRoot();
        List<String> paths = new ArrayList<>();
        if (!path.endsWithSlash() && !stripped) {
            paths.add(exactly(path));
        }
        if (path.endsWithSlash() || !hasRule(site, path.withSlash())) {
            paths.add(path.withSlash().getValue());
        }
        if (!paths.isEmpty()) {
            services.add(service(name, site, rule, plugins, paths, stripped, secured));
        }
        // 没有末尾的 / 时,网页里的相对地址会指向上一级,所以先跳转
        if (stripped && (!path.endsWithSlash() || !hasRule(site, path.withoutSlash()))) {
            services.add(slashRedirect(name + "-slash", site, rule, plugins, secured));
        }
    }

    private static boolean hasRule(SiteDomain site, RulePath path) {
        return site.getRules().stream().anyMatch(rule -> rule.getPath().equals(path));
    }

    /**
     * ~ 开头的是正则,只匹配这一个路径。它的优先级高于普通前缀,但不会抢走其他规则的请求。
     */
    private static String exactly(RulePath path) {
        return "~" + path.withoutSlash().getValue().replace(".", "\\.") + "$";
    }

    /**
     * 把 /docs 跳转到 /docs/。由 deploy 下各目录的 nginx/default.conf 生成跳转的响应。
     * 只使用规则最终的 IP 黑白名单,其他插件不用:跳转不计入限流,也不需要跨域和大小限制。
     */
    private Map<String, Object> slashRedirect(String name, SiteDomain site, SiteRule rule, RulePlugins plugins,
                                              Set<String> secured) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("name", name);
        map.put("url", "http://static:8080/slash");
        map.put("connect_timeout", CONNECT_TIMEOUT);
        map.put("read_timeout", TIMEOUT);
        map.put("write_timeout", TIMEOUT);
        map.put("routes", routes(name, site, plugins, List.of(exactly(rule.getPath())), false, secured));
        if (!plugins.ipAccess().isUnrestricted()) {
            map.put("plugins", List.of(ipRestriction(plugins.ipAccess())));
        }
        return map;
    }

    private Map<String, Object> service(String name, SiteDomain site, SiteRule rule, RulePlugins rulePlugins,
                                        List<String> paths, boolean stripped, Set<String> secured) {
        int timeout = rule.isWebsocket() ? WEBSOCKET_TIMEOUT : TIMEOUT;
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("name", name);
        switch (rule.getType()) {
            case PROXY -> {
                map.put("host", upstreamName(rule.getUpstreamId()));
                map.put("protocol", "http");
            }
            // Kong 把访客的路径接在这个地址后面,deploy 下各目录的 nginx/default.conf 按其中的站点编号找文件
            case STATIC -> map.put("url",
                    "http://static:8080/" + (rule.isSpaFallback() ? "spa" : "plain") + "/" + site.getId() + "/");
        }
        if (rule.getReadTimeout() != null) {
            // Kong 默认重试 5 次,读超时也算失败。耗时的操作不能重复执行
            map.put("retries", 0);
        }
        map.put("connect_timeout", CONNECT_TIMEOUT);
        map.put("read_timeout", rule.getReadTimeout() == null ? timeout : rule.getReadTimeout() * 1000);
        map.put("write_timeout", timeout);
        map.put("routes", routes(name, site, rulePlugins, paths, stripped, secured));
        List<Object> plugins = plugins(site, rulePlugins);
        if (!plugins.isEmpty()) {
            map.put("plugins", plugins);
        }
        return map;
    }

    /**
     * 每个域名单独一条路由:同一站点里可能有的域名已有证书,有的还没有。
     */
    private List<Object> routes(String serviceName, SiteDomain site, RulePlugins plugins, List<String> paths,
                                boolean stripped, Set<String> secured) {
        List<Object> routes = new ArrayList<>();
        for (DomainName name : site.getDomains()) {
            String domain = name.getValue();
            boolean httpsOnly = site.isForceHttps() && secured.contains(domain);
            // 每次复制一份,原因见 ipRestriction
            routes.add(route(serviceName, domain, plugins.requiresKey(), new ArrayList<>(paths), stripped, httpsOnly));
        }
        return routes;
    }

    /**
     * 规则最终生效的插件。顺序固定,不代表 Kong 的执行顺序,同名插件只有一个。
     * 继承来的访问密钥与规则自己设置的完全相同:只接受本站点的密钥,没有密钥时也不关闭鉴权。
     */
    private List<Object> plugins(SiteDomain site, RulePlugins rulePlugins) {
        List<Object> plugins = new ArrayList<>();
        if (!rulePlugins.ipAccess().isUnrestricted()) {
            plugins.add(ipRestriction(rulePlugins.ipAccess()));
        }
        if (rulePlugins.requiresKey()) {
            Map<String, Object> config = new LinkedHashMap<>();
            config.put("key_names", List.of(KEY_HEADER));
            config.put("key_in_query", false); // 网址会进入各种日志
            config.put("hide_credentials", true);
            plugins.add(plugin("key-auth", config));
            config = new LinkedHashMap<>();
            config.put("allow", List.of(keyGroup(site.getId())));
            config.put("hide_groups_header", true);
            plugins.add(plugin("acl", config));
        }
        if (rulePlugins.rateLimit() != null) {
            plugins.add(rateLimiting(rulePlugins.rateLimit(), rulePlugins.requiresKey()));
        }
        if (rulePlugins.cors() != null) {
            plugins.add(cors(rulePlugins.cors()));
        }
        if (rulePlugins.requestSize() != null) {
            plugins.add(requestSize(rulePlugins.requestSize()));
        }
        return plugins;
    }

    private Map<String, Object> ipRestriction(IpAccess access) {
        // 每次复制一份:同一个 List 出现多次时,SnakeYAML 会输出成 &id001 这样的引用
        Map<String, Object> config = new LinkedHashMap<>();
        if (!access.getAllow().isEmpty()) {
            config.put("allow", new ArrayList<>(access.getAllow()));
        }
        if (!access.getDeny().isEmpty()) {
            config.put("deny", new ArrayList<>(access.getDeny()));
        }
        return plugin("ip-restriction", config);
    }

    /**
     * 需要密钥的规则按密钥计数,其他规则按访客 IP 计数。
     */
    private Map<String, Object> rateLimiting(RateLimit limit, boolean byKey) {
        Map<String, Object> config = new LinkedHashMap<>();
        if (limit.getSecond() != null) {
            config.put("second", limit.getSecond());
        }
        if (limit.getMinute() != null) {
            config.put("minute", limit.getMinute());
        }
        if (limit.getHour() != null) {
            config.put("hour", limit.getHour());
        }
        config.put("limit_by", byKey ? "consumer" : "ip");
        config.put("policy", "local"); // 计数保存在 Kong 的内存里,不需要 Redis
        return plugin("rate-limiting", config);
    }

    /**
     * 预检请求由 Kong 直接应答(preflight_continue 为 false),不转给后端。cors 先于 key-auth 执行,
     * 所以预检请求不需要访问密钥。
     */
    private Map<String, Object> cors(CorsConfig cors) {
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("origins", new ArrayList<>(cors.getOrigins()));
        if (cors.getMethods() != null) {
            config.put("methods", new ArrayList<>(cors.getMethods()));
        }
        if (cors.getHeaders() != null) {
            config.put("headers", new ArrayList<>(cors.getHeaders()));
        }
        if (cors.getExposedHeaders() != null) {
            config.put("exposed_headers", new ArrayList<>(cors.getExposedHeaders()));
        }
        if (cors.getMaxAge() != null) {
            config.put("max_age", cors.getMaxAge());
        }
        config.put("credentials", cors.allowsCredentials());
        config.put("preflight_continue", false);
        return plugin("cors", config);
    }

    private Map<String, Object> requestSize(RequestSizeConfig size) {
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("allowed_payload_size", size.getAllowedPayloadSize());
        config.put("size_unit", size.unit());
        return plugin("request-size-limiting", config);
    }

    /**
     * 每个访问密钥对应一个 Kong 的 consumer。
     */
    private Map<String, Object> consumer(SiteAccessKey key) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("username", keyGroup(key.getSiteId()) + "-key-" + key.getId());
        map.put("keyauth_credentials", List.of(Map.of("key", key.getSecret().getValue())));
        map.put("acls", List.of(Map.of("group", keyGroup(key.getSiteId()))));
        return map;
    }

    private Map<String, Object> route(String serviceName, String domain, boolean requiresKey, List<String> paths,
                                      boolean stripped, boolean httpsOnly) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("name", serviceName + "-" + domain);
        map.put("hosts", List.of(domain));
        map.put("paths", paths);
        if (httpsOnly) {
            map.put("protocols", List.of("https"));
            // 需要密钥时不跳转:误用 HTTP 的话,密钥已经明文发出,应该让调用方直接报错
            map.put("https_redirect_status_code", requiresKey ? 426 : 308);
        } else {
            map.put("protocols", List.of("http", "https"));
        }
        map.put("strip_path", stripped);
        map.put("preserve_host", true);
        return map;
    }

    /**
     * 把域名验证请求转发给 manager。
     * 必须列出全部域名:只写路径的话,会被“域名 + /”的站点路由抢先匹配。
     */
    private Map<String, Object> acmeChallenge(List<String> domains) {
        Map<String, Object> route = new LinkedHashMap<>();
        route.put("name", "acme-challenge");
        route.put("hosts", domains);
        route.put("paths", List.of("/.well-known/acme-challenge/"));
        route.put("protocols", List.of("http", "https"));
        route.put("strip_path", false);
        Map<String, Object> service = new LinkedHashMap<>();
        service.put("name", "acme-challenge");
        service.put("url", MANAGER_URL);
        service.put("routes", List.of(route));
        return service;
    }

    /**
     * 管理域名只接受 HTTPS。/api/ 和 API 文档转给 manager。manager 不提供页面:
     * 有单独部署的前端时,其他路径都转给它;没有时只开放 /api/ 和 API 文档。
     * /api/ 没有像网站一样跳转:调用方如果误用 HTTP,密钥已经明文发出,应该让它直接报错(426)。
     * /api/ 不经过前端,直接转给 manager,操作日志才能记录访客的 IP。
     */
    private void addAdminServices(List<Object> services, String domain, AdminHost admin) {
        Map<String, Object> api = adminRoute("admin-api", domain, List.of("/api/"), 426);
        // API 文档由 manager 生成
        Map<String, Object> docs = adminRoute("admin-docs", domain,
                List.of("/ui/docs", "/ui/api-docs", "/ui/swagger-ui/"), 308);
        services.add(adminService("admin-api", MANAGER_URL, ADMIN_TIMEOUT, List.of(api, docs), admin.getAllow()));
        if (admin.getWebUrl().isEmpty()) {
            return;
        }
        // 前端的页面在根路径下:英文不带前缀,中文在 /zh-CN/,静态资源在 /assets/。
        // Kong 优先匹配较长的路径,/api/、API 文档和证书验证不会转给前端。打开页面的请求不带密钥,可以跳转
        Map<String, Object> page = adminRoute("admin-page", domain, List.of("/"), 308);
        Map<String, Object> web = adminService("admin-web", admin.getWebUrl().get(), TIMEOUT, List.of(page), admin.getAllow());
        web.put("retries", 1); // 只有一个地址。默认重试 5 次,前端停止时要等很久才返回错误
        services.add(web);
    }

    private Map<String, Object> adminService(String name, String url, int timeout, List<Object> routes,
                                             List<String> allow) {
        Map<String, Object> service = new LinkedHashMap<>();
        service.put("name", name);
        service.put("url", url);
        service.put("connect_timeout", CONNECT_TIMEOUT);
        service.put("read_timeout", timeout);
        service.put("write_timeout", timeout);
        service.put("routes", routes);
        if (!allow.isEmpty()) {
            // 每次复制一份,原因见 ipRestriction
            service.put("plugins", List.of(plugin("ip-restriction", Map.of("allow", new ArrayList<>(allow)))));
        }
        return service;
    }

    private Map<String, Object> adminRoute(String name, String domain, List<String> paths, int httpStatus) {
        Map<String, Object> route = new LinkedHashMap<>();
        route.put("name", name);
        route.put("hosts", List.of(domain));
        route.put("paths", paths);
        route.put("protocols", List.of("https"));
        route.put("https_redirect_status_code", httpStatus);
        route.put("strip_path", false);
        route.put("preserve_host", true);
        return route;
    }

    private Map<String, Object> certificate(IssuedCertificate certificate) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", UUID.nameUUIDFromBytes(certificate.getDomain().getBytes(StandardCharsets.UTF_8)).toString());
        map.put("cert", certificate.getChain());
        map.put("key", certificate.getPrivateKey());
        map.put("snis", List.of(Map.of("name", certificate.getDomain())));
        return map;
    }
}
