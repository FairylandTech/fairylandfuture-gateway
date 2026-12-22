package com.fairylandfuture.gateway.application.testkit;

import com.fairylandfuture.gateway.common.enums.ErrorCode;
import com.fairylandfuture.gateway.common.exception.DomainException;
import com.fairylandfuture.gateway.common.exception.ProxyFileException;
import com.fairylandfuture.gateway.common.exception.ProxyRejectedException;
import com.fairylandfuture.gateway.common.exception.ProxyUnavailableException;
import com.fairylandfuture.gateway.common.support.Hashes;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.IssuedCertificate;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.EffectivePlugin;
import com.fairylandfuture.gateway.domain.model.proxy.valueobject.ProxyConfiguration;
import com.fairylandfuture.gateway.domain.model.site.SiteDomain;
import com.fairylandfuture.gateway.domain.model.site.valueobject.DomainName;
import com.fairylandfuture.gateway.domain.model.site.valueobject.SiteAccessKey;
import com.fairylandfuture.gateway.domain.model.site.valueobject.SiteRule;
import com.fairylandfuture.gateway.domain.model.upstream.UpstreamDomain;
import com.fairylandfuture.gateway.domain.port.ProxyServer;

import java.io.IOException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;

/**
 * 代替 Kong 和 kong.yml。记录收到的配置,可以切换为拒绝、没有响应或写不了文件。
 * 两份配置是否相同按 {@link #describe} 的文字比较,其中只有会写进 kong.yml 的内容,
 * 与真实实现比较渲染结果的效果相同。一开始 Kong 里是空配置,kong.yml 不存在。
 */
public final class FakeProxyServer implements ProxyServer {

    /**
     * 拒绝配置时的原因,与 Kong 返回的相同。
     */
    public static final String REJECTION = "declarative config is invalid";
    private static final int MAX_BODY_BYTES = 64 * 1024 * 1024;

    /**
     * 收到的加载请求数,包括还在等待 {@link #delay} 的。
     */
    public final AtomicInteger requests = new AtomicInteger();
    private final List<ProxyConfiguration> received = new CopyOnWriteArrayList<>();
    private final List<ProxyConfiguration> checked = new CopyOnWriteArrayList<>();
    private final AtomicInteger loads = new AtomicInteger();
    public volatile Mode mode = Mode.ACCEPT;
    /**
     * 符合条件的配置一律拒绝,不管 {@link #mode} 是什么。用来模拟 Kong 只拒绝某一张证书。
     */
    public volatile Predicate<ProxyConfiguration> rejectIf = configuration -> false;
    /**
     * 符合条件的配置超过了 Kong 接受的大小:{@link #check} 和下发时抛出 DomainException,不发送。
     */
    public volatile Predicate<ProxyConfiguration> tooLargeIf = configuration -> false;
    /**
     * 每次加载配置前等待的时间,模拟响应慢的 Kong。
     */
    public volatile Duration delay = Duration.ZERO;
    private volatile ProxyConfiguration loaded;
    private volatile String loadedText = "";
    private volatile String fileText;

    /**
     * 有这张证书链的配置。
     */
    public static Predicate<ProxyConfiguration> hasChain(String chain) {
        return configuration -> configuration.getCertificates().stream()
                .anyMatch(certificate -> certificate.getChain().equals(chain));
    }

    /**
     * 有这个域名的证书的配置,不管是哪一张。
     */
    public static Predicate<ProxyConfiguration> hasCertificateOf(String domain) {
        return configuration -> configuration.getCertificates().stream()
                .anyMatch(certificate -> certificate.getDomain().equals(domain));
    }

    /**
     * 有站点绑定了这个域名的配置。
     */
    public static Predicate<ProxyConfiguration> hasSiteDomain(String domain) {
        return configuration -> configuration.getSites().stream()
                .anyMatch(site -> site.hasDomain(DomainName.restore(domain)));
    }

    /**
     * 配置里会写进 kong.yml 的全部内容,每项一行。只用来比较两份配置是否相同,不是 kong.yml 的格式。
     * 空的配置是空字符串。
     */
    public static String describe(ProxyConfiguration configuration) {
        StringBuilder text = new StringBuilder();
        for (UpstreamDomain upstream : configuration.getUpstreams()) {
            text.append("upstream ").append(upstream.getId()).append(' ').append(upstream.getTargets()).append('\n');
        }
        for (SiteDomain site : configuration.getSites()) {
            if (site.getDomains().isEmpty()) {
                continue; // 没有域名的站点不生成路由
            }
            text.append("site ").append(site.getId()).append(' ').append(site.getDomains())
                    .append(" forceHttps=").append(site.isForceHttps()).append('\n');
            for (SiteRule rule : site.getRules()) {
                text.append("  rule ").append(rule.getId()).append(' ').append(rule.getPath()).append(' ')
                        .append(rule.getType()).append(" upstream=").append(rule.getUpstreamId())
                        .append(" websocket=").append(rule.isWebsocket())
                        .append(" spaFallback=").append(rule.isSpaFallback())
                        .append(" readTimeout=").append(rule.getReadTimeout())
                        .append(" stripPrefix=").append(rule.isStripPrefix()).append('\n');
                for (EffectivePlugin plugin : configuration.pluginsOf(rule).getPlugins()) {
                    if (plugin.isEnabled()) {
                        text.append("    plugin ").append(plugin.getName()).append(' ')
                                .append(plugin.getConfig().toMap()).append('\n');
                    }
                }
            }
        }
        for (SiteAccessKey key : configuration.getAccessKeys()) {
            text.append("key ").append(key.getId()).append(" site=").append(key.getSiteId()).append(' ')
                    .append(key.getSecret().getValue()).append('\n');
        }
        for (IssuedCertificate certificate : configuration.getCertificates()) {
            text.append("certificate ").append(certificate.getDomain()).append(' ')
                    .append(digest(certificate.getChain())).append(' ')
                    .append(digest(certificate.getPrivateKey())).append('\n');
        }
        configuration.getAdminDomain().getName().ifPresent(name -> text.append("admin ").append(name)
                .append(" allow=").append(configuration.getAdminDomain().getAllow())
                .append(" web=").append(configuration.getAdminDomain().getWebUrl().orElse(null)).append('\n'));
        return text.toString();
    }

    private static String digest(String text) {
        return HexFormat.of().formatHex(Hashes.sha256(text), 0, 8);
    }

    @Override
    public void apply(ProxyConfiguration configuration) {
        String text = describe(configuration);
        load(configuration, text);
        write(text);
    }

    @Override
    public void reconcile(ProxyConfiguration configuration) {
        String text = describe(configuration);
        if (!isLoaded(text)) {
            load(configuration, text);
        }
        if (!text.equals(fileText)) {
            write(text);
        }
    }

    @Override
    public boolean isInSync(ProxyConfiguration configuration) {
        return isLoaded(describe(configuration));
    }

    @Override
    public void check(ProxyConfiguration configuration) {
        checked.add(configuration);
        checkSize(configuration);
    }

    /**
     * Kong 当前加载的配置。
     */
    public ProxyConfiguration loaded() {
        if (loaded == null) {
            throw new AssertionError("Kong 里还是空配置,没有加载过");
        }
        return loaded;
    }

    /**
     * {@link #describe} 描述的 Kong 当前的配置,空配置是空字符串。用来断言配置变了没有。
     */
    public String loadedText() {
        return loadedText;
    }

    /**
     * Kong 加载成功的次数。被拒绝和没有响应的不算,加载后才报错的算。
     */
    public int loads() {
        return loads.get();
    }

    /**
     * 每次提交给 Kong 的配置,包括被拒绝和没有响应的。
     */
    public List<ProxyConfiguration> received() {
        return List.copyOf(received);
    }

    /**
     * 每次只检查、没有发送的配置。
     */
    public List<ProxyConfiguration> checked() {
        return List.copyOf(checked);
    }

    /**
     * kong.yml 的内容是否与 Kong 当前的配置相同。
     */
    public boolean fileMatchesLoaded() {
        return loadedText.equals(fileText);
    }

    /**
     * 绕过 manager 改掉 Kong 里的配置,例如 Kong 重启后加载了旧的 kong.yml。null 表示空配置。不计入加载次数。
     */
    public void replaceLoaded(ProxyConfiguration configuration) {
        loaded = configuration;
        loadedText = configuration == null ? "" : describe(configuration);
    }

    /**
     * kong.yml 被删除。
     */
    public void deleteFile() {
        fileText = null;
    }

    private void load(ProxyConfiguration configuration, String text) {
        checkSize(configuration);
        requests.incrementAndGet();
        received.add(configuration);
        try {
            Thread.sleep(delay);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ProxyUnavailableException("提交配置失败", e);
        }
        Mode current = rejectIf.test(configuration) ? Mode.REJECT : mode;
        if (current == Mode.ACCEPT || current == Mode.ERROR_AFTER_LOADING || current == Mode.FILE_ERROR) {
            loaded = configuration;
            loadedText = text;
            loads.incrementAndGet();
        }
        if (current == Mode.REJECT) {
            throw new ProxyRejectedException(REJECTION);
        }
        if (current == Mode.UNAVAILABLE || current == Mode.ERROR_AFTER_LOADING) {
            throw new ProxyUnavailableException("Kong 返回状态码 500", null);
        }
    }

    private void write(String text) {
        if (mode == Mode.FILE_ERROR) {
            throw new ProxyFileException("写入 kong.yml 失败", new IOException("设备上没有空间"));
        }
        fileText = text;
    }

    private boolean isLoaded(String text) {
        if (mode == Mode.UNAVAILABLE) {
            throw new ProxyUnavailableException("读取状态失败", null);
        }
        return text.equals(loadedText);
    }

    private void checkSize(ProxyConfiguration configuration) {
        if (tooLargeIf.test(configuration)) {
            throw DomainException.invalid(ErrorCode.VALIDATION_FAILED, "生成的 Kong 配置过大,修改没有保存",
                    Map.of("limitBytes", MAX_BODY_BYTES, "actualBytes", MAX_BODY_BYTES + 1));
        }
    }

    public enum Mode {
        /**
         * 加载配置并写入 kong.yml。
         */
        ACCEPT,
        /**
         * 配置没有通过校验,旧配置继续生效:ProxyRejectedException。
         */
        REJECT,
        /**
         * 连不上:加载和查询状态都抛出 ProxyUnavailableException,配置没有生效。
         */
        UNAVAILABLE,
        /**
         * 配置已经生效,但 Kong 返回了错误或超时:ProxyUnavailableException。
         */
        ERROR_AFTER_LOADING,
        /**
         * Kong 已经加载,但写不了 kong.yml:ProxyFileException。
         */
        FILE_ERROR
    }
}
