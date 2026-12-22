package com.fairylandfuture.gateway.infrastructure.adapter.kong;

import com.fairylandfuture.gateway.common.exception.DomainException;
import com.fairylandfuture.gateway.common.exception.ProxyFileException;
import com.fairylandfuture.gateway.common.exception.ProxyRejectedException;
import com.fairylandfuture.gateway.common.exception.ProxyUnavailableException;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.IssuedCertificate;
import com.fairylandfuture.gateway.domain.model.proxy.valueobject.ProxyConfiguration;
import com.fairylandfuture.gateway.domain.model.site.SiteDomain;
import com.fairylandfuture.gateway.domain.model.site.valueobject.AdminHost;
import com.fairylandfuture.gateway.domain.model.site.valueobject.DomainName;
import com.fairylandfuture.gateway.domain.model.site.valueobject.RulePath;
import com.fairylandfuture.gateway.domain.model.site.valueobject.SiteRule;
import com.fairylandfuture.gateway.domain.model.upstream.UpstreamDomain;
import com.fairylandfuture.gateway.domain.model.upstream.valueobject.Target;
import com.fairylandfuture.gateway.domain.port.ProxyServer;
import com.fairylandfuture.gateway.infrastructure.adapter.kong.FakeKong.Mode;
import com.fairylandfuture.gateway.infrastructure.config.GatewayProperties;
import com.fairylandfuture.gateway.infrastructure.config.KongRestClients;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

/**
 * 什么时候把配置交给 Kong、什么时候写 kong.yml,以及各种故障抛出哪一种异常。
 * 渲染器、客户端和文件都是生产用的类,连着 FakeKong 和临时目录,不启动 Spring。
 * 失败之后数据库怎么处理(回滚、保留证书、换回原来的证书)由 application 决定,不在这里测试。
 */
class KongProxyServerTest {

    private static final String EMPTY_YAML = "_format_version: '3.0'\n";
    private static final ProxyConfiguration EMPTY = configuration(List.of(), List.of(), List.of());
    private static final ProxyConfiguration A = site("a.example.com");
    private static final ProxyConfiguration B = site("b.example.com");

    @TempDir
    private Path dir;
    private Path kongYml;
    private FakeKong kong;
    private ProxyServer proxy;

    private static ProxyConfiguration site(String domain, IssuedCertificate... certificates) {
        var upstream = UpstreamDomain.builder().id(1L).name("a").targets(List.of(new Target("a", 80))).build();
        var site = SiteDomain.builder().id(1L).name("a").ownerId(1).ownerName("admin")
                .domains(DomainName.parseAll(List.of(domain))).forceHttps(true)
                .rules(List.of(SiteRule.proxy(RulePath.parse("/"), 1, "a", false).withId(1L))).build();
        return configuration(List.of(upstream), List.of(site), List.of(certificates));
    }

    private static ProxyConfiguration configuration(List<UpstreamDomain> upstreams, List<SiteDomain> sites,
                                                    List<IssuedCertificate> certificates) {
        return new ProxyConfiguration(upstreams, sites, Map.of(), List.of(), certificates, new AdminHost(null, null));
    }

    private static String yaml(ProxyConfiguration configuration) {
        return new KongConfigRenderer().render(configuration);
    }

    private static ProxyServer proxy(RestClient http, Path file) {
        return proxy(new KongConfigRenderer(), http, file);
    }

    private static ProxyServer proxy(KongConfigRenderer renderer, RestClient http, Path file) {
        GatewayProperties properties = new GatewayProperties();
        properties.setKongConfigFile(file);
        return new KongProxyServer(renderer, new KongClient(http), new KongConfigFile(properties));
    }

    /**
     * 写日志时能看到的全部文字:异常和它的各层原因。
     */
    private static String logged(Throwable e) {
        StringWriter text = new StringWriter();
        e.printStackTrace(new PrintWriter(text));
        return text.toString();
    }

    @BeforeEach
    void start() throws IOException {
        kong = new FakeKong();
        kongYml = dir.resolve("kong.yml");
        proxy = proxy(KongRestClients.create(kong.url()), kongYml);
    }

    @AfterEach
    void stop() {
        kong.stop();
    }

    /**
     * 重新写入时文件被整个换掉,这个标识会变。用来确认文件没有被重写。
     */
    private Object fileKey() throws IOException {
        return Files.readAttributes(kongYml, BasicFileAttributes.class).fileKey();
    }

    // ---------- 下发 ----------

    @Test
    void applyLoadsConfigAndSavesTheSameText() {
        proxy.apply(A);

        assertThat(kong.config).isEqualTo(yaml(A)).contains("- a.example.com");
        assertThat(kongYml).hasContent(kong.config);
        assertThat(kong.loads).isEqualTo(1);
        assertThat(proxy.isInSync(A)).isTrue();
    }

    @Test
    void rejectedConfigLeavesKongAndFileUnchanged() {
        proxy.apply(A);
        kong.mode = Mode.REJECT;

        assertThatThrownBy(() -> proxy.apply(B))
                .isInstanceOf(ProxyRejectedException.class).hasMessage("declarative config is invalid");

        assertThat(kongYml).hasContent(yaml(A));
        assertThat(proxy.isInSync(A)).isTrue();
    }

    @Test
    void failingKongLeavesFileUnchanged() {
        proxy.apply(A);
        kong.mode = Mode.ERROR;

        assertThatThrownBy(() -> proxy.apply(B)).isInstanceOf(ProxyUnavailableException.class);

        assertThat(kongYml).hasContent(yaml(A));
        assertThat(proxy.isInSync(A)).isTrue();
    }

    /**
     * Kong 报错,但其实已经加载。调用方回滚之后,数据库里还是原来的配置,校准时把 Kong 改回去。
     */
    @Test
    void reconcileUndoesConfigThatLoadedDespiteTheError() {
        proxy.apply(A);
        kong.mode = Mode.ERROR_AFTER_LOADING;

        assertThatThrownBy(() -> proxy.apply(B)).isInstanceOf(ProxyUnavailableException.class);
        assertThat(kong.config).isEqualTo(yaml(B));
        assertThat(kongYml).as("不能确定生效了的配置不写进文件").hasContent(yaml(A));
        assertThat(proxy.isInSync(A)).isFalse();

        kong.mode = Mode.ACCEPT;
        proxy.reconcile(A);

        assertThat(kong.config).isEqualTo(yaml(A));
        assertThat(kongYml).hasContent(yaml(A));
    }

    /**
     * 超时的时候不知道 Kong 有没有加载,kong.yml 不能先写。调用方保存了修改的话,校准时 Kong 已经是新配置,只补写文件。
     */
    @Test
    void reconcileSavesConfigThatLoadedAfterTheTimeout() {
        ProxyServer impatient = proxy(KongRestClients.withReadTimeout(kong.url(), Duration.ofMillis(200)), kongYml);
        kong.delay = Duration.ofMillis(600);

        assertThatThrownBy(() -> impatient.apply(A)).isInstanceOf(ProxyUnavailableException.class);
        assertThat(kongYml).doesNotExist();
        Awaitility.await().atMost(Duration.ofSeconds(5)).until(() -> kong.loads == 1);

        kong.delay = Duration.ZERO;
        proxy.reconcile(A);

        assertThat(kong.loads).isEqualTo(1);
        assertThat(kongYml).hasContent(yaml(A));
    }

    /**
     * 目录没有权限、磁盘满等原因写不了 kong.yml 时,Kong 已经用上了新配置,调用方要能与“Kong 没有响应”区分开。
     */
    @Test
    void unwritableFileIsReportedAfterKongHasLoaded() throws IOException {
        Path missing = dir.resolve("missing");
        Path file = missing.resolve("kong.yml");
        ProxyServer blocked = proxy(KongRestClients.create(kong.url()), file);

        assertThatThrownBy(() -> blocked.apply(A)).isInstanceOf(ProxyFileException.class);
        assertThat(kong.config).isEqualTo(yaml(A));
        assertThat(blocked.isInSync(A)).isTrue();
        assertThatThrownBy(() -> blocked.reconcile(A)).as("仍然写不了").isInstanceOf(ProxyFileException.class);

        Files.createDirectory(missing);
        blocked.reconcile(A);

        assertThat(kong.loads).as("Kong 已经是这份配置,只补写文件").isEqualTo(1);
        assertThat(file).hasContent(yaml(A));
    }

    @Test
    void unreachableKongFailsEverythingThatNeedsIt() {
        kong.stop();

        assertThatThrownBy(() -> proxy.apply(A)).isInstanceOf(ProxyUnavailableException.class);
        assertThatThrownBy(() -> proxy.reconcile(A)).isInstanceOf(ProxyUnavailableException.class);
        assertThatThrownBy(() -> proxy.isInSync(A)).isInstanceOf(ProxyUnavailableException.class);
        assertThat(kongYml).doesNotExist();
    }

    /**
     * 异常会写进日志,被拒绝的原因还会返回给调用方。提交的配置和 Kong 的响应里都有证书私钥。
     */
    @Test
    void errorsDoNotExposePrivateKeys() {
        String secret = "MIGHAgEAMBMGByqGSM49AgEG";
        ProxyConfiguration secured = site("a.example.com", new IssuedCertificate("a.example.com", "CERT\n",
                "-----BEGIN PRIVATE KEY-----\n" + secret + "\n-----END PRIVATE KEY-----\n"));
        assertThat(yaml(secured)).contains(secret);
        String echo = """
                {"message":"declarative config is invalid","flattened_errors":[{"entity":{"key":"%s"}}]}"""
                .formatted(secret);

        Throwable unwritable = catchThrowable(() ->
                proxy(KongRestClients.create(kong.url()), dir.resolve("missing/kong.yml")).apply(secured));
        kong.mode = Mode.REJECT;
        kong.rejection = echo;
        Throwable rejected = catchThrowable(() -> proxy.apply(secured));
        kong.mode = Mode.ERROR;
        kong.errorBody = echo;
        Throwable failed = catchThrowable(() -> proxy.apply(secured));
        kong.stop();
        Throwable unreachable = catchThrowable(() -> proxy.apply(secured));

        assertThat(unwritable).isInstanceOf(ProxyFileException.class);
        assertThat(rejected).isInstanceOf(ProxyRejectedException.class);
        assertThat(failed).isInstanceOf(ProxyUnavailableException.class);
        assertThat(unreachable).isInstanceOf(ProxyUnavailableException.class);
        assertThat(List.of(unwritable, rejected, failed, unreachable))
                .allSatisfy(e -> assertThat(logged(e)).doesNotContain(secret, "PRIVATE KEY"));
    }

    // ---------- 校准 ----------

    /**
     * 两次的配置是分别生成的,内容相同就不重新下发。
     */
    @Test
    void reconcileDoesNothingWhenKongAndFileAreUpToDate() throws IOException {
        proxy.apply(site("a.example.com"));
        Object written = fileKey();

        proxy.reconcile(site("a.example.com"));

        assertThat(kong.loads).isEqualTo(1);
        assertThat(fileKey()).isEqualTo(written);
    }

    /**
     * Kong 重启后没有配置,kong.yml 也丢了。
     */
    @Test
    void reconcileRestoresKongAndFile() throws IOException {
        proxy.apply(A);
        kong.config = "";
        Files.delete(kongYml);

        proxy.reconcile(A);

        assertThat(kong.config).isEqualTo(yaml(A));
        assertThat(kongYml).hasContent(yaml(A));
    }

    @Test
    void reconcileReloadsKongWithoutRewritingTheFile() throws IOException {
        proxy.apply(A);
        Object written = fileKey();
        kong.config = yaml(B);

        proxy.reconcile(A);

        assertThat(kong.config).isEqualTo(yaml(A));
        assertThat(kong.loads).isEqualTo(2);
        assertThat(fileKey()).isEqualTo(written);
    }

    @Test
    void reconcileRewritesTheFileWithoutReloadingKong() throws IOException {
        proxy.apply(A);
        Files.writeString(kongYml, yaml(B));

        proxy.reconcile(A);

        assertThat(kongYml).hasContent(yaml(A));
        assertThat(kong.loads).isEqualTo(1);
    }

    /**
     * 校准被拒绝后,调用方会换一份配置再校准。换回 Kong 正在使用的那一份时不用再提交。
     */
    @Test
    void rejectedReconcileLeavesFileUnchanged() {
        proxy.apply(A);
        kong.rejectIfContains = "b.example.com";

        assertThatThrownBy(() -> proxy.reconcile(B))
                .isInstanceOf(ProxyRejectedException.class).hasMessage("declarative config is invalid");
        assertThat(kongYml).hasContent(yaml(A));

        proxy.reconcile(A);
        assertThat(kong.requests).as("被拒绝之后没有再提交").hasValue(2);
    }

    @Test
    void reconcileDoesNotLoadWhenStatusIsUnknown() {
        kong.statusCode = 503;

        assertThatThrownBy(() -> proxy.reconcile(A)).isInstanceOf(ProxyUnavailableException.class);
        assertThatThrownBy(() -> proxy.isInSync(A)).isInstanceOf(ProxyUnavailableException.class);

        assertThat(kong.requests).hasValue(0);
    }

    @Test
    void kongThatReportsNoHashIsOutOfSync() {
        proxy.apply(A);
        kong.statusBody = "{\"server\":{\"total_requests\":1}}";

        assertThat(proxy.isInSync(A)).isFalse();
    }

    // ---------- 空配置 ----------

    /**
     * 没有任何内容时,Kong 报告的不是配置的 MD5。刚装好的网关不能因此每次校准都下发一遍。
     */
    @Test
    void emptyConfigurationMatchesKongWithoutConfig() {
        assertThat(proxy.isInSync(EMPTY)).isTrue();

        proxy.reconcile(EMPTY);

        assertThat(kong.loads).as("Kong 也没有任何配置,不用下发").isZero();
        assertThat(kongYml).hasContent(EMPTY_YAML);
    }

    @Test
    void reconcileClearsKongOnlyOnce() {
        kong.config = "_format_version: '3.0'\nupstreams:\n- name: up-1\n";
        assertThat(proxy.isInSync(EMPTY)).isFalse();

        proxy.reconcile(EMPTY);
        assertThat(kong.config).isEqualTo(EMPTY_YAML);

        proxy.reconcile(EMPTY);
        assertThat(kong.loads).as("清空后不重复下发").isEqualTo(1);
        assertThat(proxy.isInSync(EMPTY)).isTrue();
    }

    // ---------- 状态和检查 ----------

    @Test
    void isInSyncOnlyAsksKong() throws IOException {
        proxy.apply(A);
        assertThat(proxy.isInSync(A)).isTrue();
        assertThat(proxy.isInSync(B)).isFalse();

        kong.config = yaml(B);
        Files.delete(kongYml);

        assertThat(proxy.isInSync(A)).isFalse();
        assertThat(proxy.isInSync(B)).as("不看 kong.yml").isTrue();
        assertThat(kong.requests).as("不下发").hasValue(1);
        assertThat(kongYml).doesNotExist();
    }

    /**
     * 预览用的检查不能碰 Kong:Kong 停了也能检查。
     */
    @Test
    void checkNeedsNeitherKongNorFile() {
        kong.stop();

        proxy.check(A);

        assertThat(kongYml).doesNotExist();
    }

    /**
     * 真的渲染一份超过上限的配置要几秒,这里直接给出渲染的结果。
     */
    @Test
    void oversizedConfigurationIsNotSent() {
        String oversized = "a".repeat(KongClient.MAX_BODY_BYTES);
        ProxyServer proxy = proxy(new KongConfigRenderer() {
            @Override
            String render(ProxyConfiguration configuration) {
                return oversized;
            }
        }, KongRestClients.create(kong.url()), kongYml);

        assertThatThrownBy(() -> proxy.check(A))
                .isInstanceOf(DomainException.class).hasMessageContaining("超过上限 67108864 字节");
        assertThatThrownBy(() -> proxy.apply(A)).isInstanceOf(DomainException.class);

        assertThat(kong.requests).hasValue(0);
        assertThat(kongYml).doesNotExist();
    }
}
