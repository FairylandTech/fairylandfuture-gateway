package com.fairylandfuture.gateway.application.service;

import com.fairylandfuture.gateway.application.contract.command.SiteCommand.RuleCommand;
import com.fairylandfuture.gateway.application.contract.result.release.PublishedRelease;
import com.fairylandfuture.gateway.application.contract.result.release.ReleaseResult;
import com.fairylandfuture.gateway.application.contract.result.site.SiteResult;
import com.fairylandfuture.gateway.application.contract.result.site.SiteResult.RuleResult;
import com.fairylandfuture.gateway.application.testkit.FakeProxyServer.Mode;
import com.fairylandfuture.gateway.application.testkit.GatewayFixture;
import com.fairylandfuture.gateway.common.enums.ErrorCode;
import com.fairylandfuture.gateway.common.enums.SiteRuleType;
import com.fairylandfuture.gateway.common.exception.DomainException;
import com.fairylandfuture.gateway.common.exception.DomainException.Type;
import com.fairylandfuture.gateway.common.exception.ProxyUnavailableException;
import com.fairylandfuture.gateway.common.support.Hashes;
import com.fairylandfuture.gateway.domain.model.release.ReleaseDomain;
import com.fairylandfuture.gateway.domain.model.site.valueobject.SiteRule;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.IntFunction;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static com.fairylandfuture.gateway.application.testkit.Commands.proxy;
import static com.fairylandfuture.gateway.application.testkit.Commands.site;
import static com.fairylandfuture.gateway.application.testkit.Commands.staticFiles;
import static com.fairylandfuture.gateway.application.testkit.DomainAssertions.assertRejected;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

/**
 * 发布静态文件的用例:版本号、切换、保留几个版本、失败和重启之后与数据库保持一致。
 * 站点目录换成了 FakeReleaseStorage,它把上传的内容原样当作一个版本。zip 的检查、解压和 current 链接
 * 由 gateway-infrastructure 的 FileReleaseStorageTest 和 ReleaseArchiveTest 验证。
 */
class ReleaseTest {

    // 与以前的集成测试一样保留 3 个版本,默认的 5 个要多发布几次才看得到清理
    private final GatewayFixture gateway = new GatewayFixture(settings -> settings.releaseKeep(3));
    private SiteResult created;

    private static InputStream upload(String content) {
        return new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * 存储在接收时拒绝的上传。真实的存储检查 zip 不合格时,异常同样从 stage 里抛出。
     */
    private static InputStream rejectedWith(DomainException rejection) {
        return new InputStream() {
            @Override
            public int read() {
                throw rejection;
            }
        };
    }

    /**
     * 同时执行,返回各自的结果。
     */
    private static <T> List<T> inParallel(int threads, IntFunction<Callable<T>> task) throws Exception {
        List<Callable<T>> tasks = IntStream.range(0, threads).mapToObj(task).toList();
        List<T> results = new ArrayList<>();
        try (var pool = Executors.newFixedThreadPool(threads)) {
            for (Future<T> future : pool.invokeAll(tasks)) {
                try {
                    results.add(future.get());
                } catch (ExecutionException e) {
                    throw new AssertionError("并发的调用失败", e.getCause());
                }
            }
        }
        return results;
    }

    static Stream<Named<RuleCommand.RuleCommandBuilder>> rulesWithFieldsOfTheOtherType() {
        return Stream.of(
                Named.of("STATIC 带 upstream", staticFiles("/").upstream("a")),
                Named.of("STATIC 带 websocket", staticFiles("/").websocket(true)),
                Named.of("STATIC 带 readTimeout", staticFiles("/").readTimeout(60)),
                Named.of("PROXY 没有 upstream", RuleCommand.builder().path("/").type(SiteRuleType.PROXY)),
                Named.of("PROXY 带 stripPrefix", proxy("/", "a").stripPrefix(true)),
                Named.of("PROXY 带 spaFallback", proxy("/", "a").spaFallback(true)));
    }

    @BeforeEach
    void createStaticSite() {
        created = gateway.createSite(site("www.example.com", staticFiles("/").spaFallback(true)).name("官网").build());
    }

    @AfterEach
    void closesEveryUpload() {
        assertThat(gateway.storage.openStaged()).as("没有关闭的上传会在站点目录里留下临时文件").isZero();
    }

    private PublishedRelease publish(String content) throws IOException {
        return gateway.releaseService.publish(1, upload(content));
    }

    /**
     * 访客现在看到的内容。
     */
    private String served() {
        return new String(gateway.storage.served(1), StandardCharsets.UTF_8);
    }

    /**
     * 数据库里站点 1 的版本号,新版本在前。
     */
    private List<Integer> numbers() {
        return gateway.releases.findAll(1).stream().map(ReleaseDomain::getNumber).toList();
    }

    /**
     * 数据库里站点 1 正在使用的版本。
     */
    private Integer current() {
        return gateway.siteService.get(1).getCurrentRelease();
    }

    // ---------- 发布和切换 ----------

    @Test
    void staticSiteStartsWithoutRelease() {
        assertThat(created.getCurrentRelease()).isNull();
        assertThat(created.getRules()).extracting(RuleResult::getPath, RuleResult::getType, RuleResult::getSpaFallback)
                .containsExactly(tuple("/", SiteRuleType.STATIC, true));
        assertThat(gateway.releaseService.list(1)).isEmpty();
        assertThat(gateway.storage.active(1)).isNull();
        assertThat(gateway.configuredSite(1).getRules()).as("Kong 按 spaFallback 选择 static 容器的地址")
                .extracting(SiteRule::getType, SiteRule::isSpaFallback)
                .containsExactly(tuple(SiteRuleType.STATIC, true));
    }

    @Test
    void publishesUpload() throws IOException {
        PublishedRelease published = publish("v1");

        assertThat(published.isCreated()).isTrue();
        ReleaseResult release = published.getRelease();
        assertThat(release.getNumber()).isEqualTo(1);
        assertThat(release.isCurrent()).isTrue();
        // 大小、文件数和校验值由存储给出,原样保存
        assertThat(release.getSize()).isEqualTo(2);
        assertThat(release.getFileCount()).isEqualTo(1);
        assertThat(release.getSha256())
                .isEqualTo(HexFormat.of().formatHex(Hashes.newSha256().digest("v1".getBytes(StandardCharsets.UTF_8))));
        assertThat(release.getCreatedAt()).isNotNull();
        assertThat(served()).isEqualTo("v1");
        assertThat(current()).isEqualTo(1);
        assertThat(gateway.releaseService.list(1)).singleElement().usingRecursiveComparison().isEqualTo(release);
        assertThat(gateway.audit.last()).as("操作日志里记下发布的是哪个版本").isEqualTo("版本 1");
    }

    @Test
    void publishingDoesNotTouchKong() throws IOException {
        int requests = gateway.proxy.requests.get();
        gateway.proxy.mode = Mode.UNAVAILABLE;

        assertThat(publish("v1").isCreated()).isTrue();

        assertThat(gateway.proxy.requests).hasValue(requests);
    }

    @Test
    void rollsBackAndForward() throws IOException {
        publish("v1");
        publish("v2");
        assertThat(served()).isEqualTo("v2");

        ReleaseResult activated = gateway.releaseService.activate(1, 1);
        assertThat(activated.getNumber()).isEqualTo(1);
        assertThat(activated.isCurrent()).isTrue();
        assertThat(served()).isEqualTo("v1");
        assertThat(gateway.releaseService.list(1)).extracting(ReleaseResult::getNumber, ReleaseResult::isCurrent)
                .containsExactly(tuple(2, false), tuple(1, true));
        assertThat(gateway.audit.last()).isEqualTo("版本 1");

        gateway.releaseService.activate(1, 2);
        assertThat(served()).isEqualTo("v2");
        assertRejected(() -> gateway.releaseService.activate(1, 9), Type.NOT_FOUND, ErrorCode.RELEASE_NOT_FOUND)
                .withMessageContaining("9");
        assertThat(served()).isEqualTo("v2");
        assertThat(current()).isEqualTo(2);
    }

    /**
     * 管理员的请求不经过“站点是不是自己的”检查,站点不存在要由这里报告。
     */
    @Test
    void unknownSiteIsNotFound() {
        assertRejected(() -> gateway.releaseService.list(99), Type.NOT_FOUND, ErrorCode.SITE_NOT_FOUND);
        assertRejected(() -> gateway.releaseService.activate(99, 1), Type.NOT_FOUND, ErrorCode.SITE_NOT_FOUND);
    }

    @Test
    void keepsLatestReleases() throws IOException {
        for (int i = 1; i <= 5; i++) {
            publish("v" + i);
        }
        assertThat(numbers()).containsExactly(5, 4, 3);
        assertThat(gateway.storage.installed(1)).as("文件一起清理").containsExactly(3, 4, 5);

        gateway.releaseService.activate(1, 3);
        publish("v6");
        assertThat(served()).isEqualTo("v6");
        assertThat(numbers()).containsExactly(6, 5, 4);
        assertThat(gateway.storage.installed(1)).containsExactly(4, 5, 6);
    }

    /**
     * 版本号在站点的锁里确定。锁本身由 gateway-infrastructure 的 ReleaseRepositoryTest 验证。
     */
    @Test
    void concurrentUploadsGetDifferentNumbers() throws Exception {
        List<PublishedRelease> published = inParallel(6, i -> () -> publish("x" + i));

        assertThat(published).allMatch(PublishedRelease::isCreated);
        assertThat(published).extracting(release -> release.getRelease().getNumber())
                .containsExactlyInAnyOrder(1, 2, 3, 4, 5, 6);
        assertThat(numbers()).containsExactly(6, 5, 4);
        assertThat(gateway.storage.active(1)).isEqualTo(6);
        assertThat(gateway.storage.installed(1)).containsExactly(4, 5, 6);
    }

    @Test
    void uploadingTheCurrentReleaseAgainChangesNothing() throws IOException {
        assertThat(publish("v1").isCreated()).isTrue();

        PublishedRelease again = publish("v1");
        assertThat(again.isCreated()).isFalse();
        assertThat(again.getRelease().getNumber()).isEqualTo(1);
        assertThat(again.getRelease().isCurrent()).isTrue();
        assertThat(numbers()).containsExactly(1);
        assertThat(gateway.storage.installed(1)).containsExactly(1);

        publish("v2");
        PublishedRelease back = publish("v1");
        assertThat(back.isCreated()).as("与以前的版本相同时仍然新建").isTrue();
        assertThat(back.getRelease().getNumber()).isEqualTo(3);
        assertThat(back.getRelease().isCurrent()).isTrue();
        assertThat(served()).isEqualTo("v1");
    }

    /**
     * 网络超时后重试,可能同时有几个相同的上传。
     */
    @Test
    void concurrentIdenticalUploadsCreateOneRelease() throws Exception {
        List<PublishedRelease> published = inParallel(6, i -> () -> publish("x"));

        assertThat(published).filteredOn(PublishedRelease::isCreated).hasSize(1);
        assertThat(published).extracting(release -> release.getRelease().getNumber()).containsOnly(1);
        assertThat(numbers()).containsExactly(1);
        assertThat(gateway.storage.installed(1)).containsExactly(1);
    }

    @Test
    void uploadingAgainRepairsMissingFiles() throws IOException {
        publish("v1");
        gateway.storage.deleteRelease(1, 1);

        PublishedRelease repaired = publish("v1");

        assertThat(repaired.isCreated()).as("正在使用的版本没有文件,不能当作已经发布").isTrue();
        assertThat(repaired.getRelease().getNumber()).isEqualTo(2);
        assertThat(served()).isEqualTo("v1");
    }

    // ---------- 失败之后 ----------

    @Test
    void failedUploadKeepsCurrentRelease() throws IOException {
        publish("v1");
        DomainException invalid = DomainException.invalid(ErrorCode.PACKAGE_INVALID, "zip 的根目录没有 index.html",
                Map.of());
        IOException interrupted = new IOException("连接中断");

        assertThatThrownBy(() -> gateway.releaseService.publish(1, rejectedWith(invalid)))
                .as("原样抛出,错误码和说明直接返回给调用方").isSameAs(invalid);
        gateway.storage.stageFailure = interrupted;
        assertThatThrownBy(() -> publish("v2")).isSameAs(interrupted);

        assertThat(served()).isEqualTo("v1");
        assertThat(numbers()).containsExactly(1);
        gateway.storage.stageFailure = null;
        assertThat(publish("v2").getRelease().getNumber()).isEqualTo(2);
    }

    @Test
    void keepsCurrentReleaseWhenFilesCannotBeWritten() throws IOException {
        publish("v1");
        gateway.storage.failInstall = true;

        assertThatThrownBy(() -> publish("v2")).isInstanceOf(UncheckedIOException.class);

        assertThat(numbers()).containsExactly(1);
        assertThat(current()).isEqualTo(1);
        assertThat(served()).isEqualTo("v1");
    }

    @Test
    void keepsCurrentReleaseWhenSwitchingFails() throws IOException {
        publish("v1");
        publish("v2");
        gateway.storage.failActivate = true;

        assertThatThrownBy(() -> gateway.releaseService.activate(1, 1)).isInstanceOf(UncheckedIOException.class);
        assertThat(current()).as("数据库里的版本与访客看到的一致").isEqualTo(2);
        assertThat(served()).isEqualTo("v2");

        assertThatThrownBy(() -> publish("v3")).isInstanceOf(UncheckedIOException.class);
        assertThat(numbers()).as("切换不了的新版本不保存").containsExactly(2, 1);
        assertThat(current()).isEqualTo(2);
        assertThat(served()).isEqualTo("v2");
    }

    /**
     * 链接在事务的最后切换。提交失败时数据库回到原来的版本,而链接已经指向新版本,要按数据库改回来。
     */
    @Test
    void restoresLinkWhenCommitFails() throws IOException {
        RuntimeException lost = new IllegalStateException("数据库连接断开");
        gateway.transaction.failNextCommit(lost);
        assertThatThrownBy(() -> publish("v1")).isSameAs(lost);
        assertThat(numbers()).isEmpty();
        assertThat(gateway.storage.active(1)).as("没有发布过的站点不留下链接").isNull();

        publish("v1");
        publish("v2");
        gateway.transaction.failNextCommit(lost);
        assertThatThrownBy(() -> gateway.releaseService.activate(1, 1)).isSameAs(lost);
        assertThat(current()).isEqualTo(2);
        assertThat(served()).isEqualTo("v2");
    }

    /**
     * 版本号按数据库里的版本确定。上次的发布没有完成时,站点目录里留着同一个编号的文件,由存储替换。
     */
    @Test
    void replacesLeftoverOfUnfinishedRelease() throws IOException {
        gateway.transaction.failNextCommit(new IllegalStateException("数据库连接断开"));
        assertThatThrownBy(() -> publish("old")).isInstanceOf(IllegalStateException.class);
        assertThat(gateway.storage.installed(1)).as("文件已经写入,版本没有保存").containsExactly(1);

        PublishedRelease published = publish("v1");

        assertThat(published.getRelease().getNumber()).isEqualTo(1);
        assertThat(served()).isEqualTo("v1");
    }

    // ---------- 删除站点和重启 ----------

    @Test
    void deletingSiteDeletesFiles() throws IOException {
        publish("v1");

        gateway.siteService.delete(1);

        assertThat(gateway.storage.installed(1)).isEmpty();
        assertThat(gateway.storage.active(1)).isNull();
        assertThat(gateway.database.releases.size()).isZero();
    }

    @Test
    void keepsFilesWhenDeletingSiteFails() throws IOException {
        publish("v1");
        gateway.proxy.mode = Mode.UNAVAILABLE;

        assertThatThrownBy(() -> gateway.siteService.delete(1)).isInstanceOf(ProxyUnavailableException.class);

        assertThat(served()).isEqualTo("v1");
        assertThat(numbers()).containsExactly(1);
    }

    @Test
    void restoresLinkFromDatabaseOnStartup() throws IOException {
        publish("v1");
        publish("v2");
        gateway.storage.point(1, 1);

        gateway.releaseService.restoreAll();

        assertThat(served()).isEqualTo("v2");
    }

    /**
     * 一个站点的文件丢了,不能让 manager 启动失败,也不能挡住后面的站点。
     */
    @Test
    void startupRestoresOtherSitesWhenOneIsBroken() throws IOException {
        gateway.createSite(site("docs.example.com", staticFiles("/")).name("文档").build());
        publish("v1");
        gateway.releaseService.publish(2, upload("docs"));
        gateway.storage.deleteRelease(1, 1);
        gateway.storage.point(1, null);
        gateway.storage.point(2, null);

        gateway.releaseService.restoreAll();

        assertThat(gateway.storage.active(1)).isNull();
        assertThat(gateway.storage.active(2)).isEqualTo(1);
    }

    // ---------- 规则校验 ----------

    @Test
    void needsStaticRule() throws IOException {
        gateway.createUpstream("a", "a:80");
        gateway.createSite("api.example.com", "/", "a");
        InputStream upload = upload("x");

        assertRejected(() -> gateway.releaseService.publish(2, upload), Type.CONFLICT, ErrorCode.STATIC_RULE_REQUIRED)
                .withMessageContaining("STATIC");
        assertRejected(() -> gateway.releaseService.publish(99, upload), Type.NOT_FOUND, ErrorCode.SITE_NOT_FOUND);

        assertThat(upload.available()).as("拒绝之前不接收上传的内容").isEqualTo(1);
        assertThat(gateway.database.releases.size()).isZero();
    }

    @ParameterizedTest
    @MethodSource("rulesWithFieldsOfTheOtherType")
    void rejectsFieldsOfTheOtherType(RuleCommand.RuleCommandBuilder rule) {
        gateway.createUpstream("a", "a:80");
        int loads = gateway.proxy.loads();

        assertRejected(() -> gateway.createSite(site("x.example.com", rule).name("x").build()),
                Type.INVALID, ErrorCode.VALIDATION_FAILED);

        assertThat(gateway.database.sites.size()).as("只有开始时创建的站点").isEqualTo(1);
        assertThat(gateway.proxy.loads()).isEqualTo(loads);
    }

    @Test
    void combinesStaticAndProxyRules() {
        gateway.createUpstream("a", "a:80");

        SiteResult updated = gateway.siteService.update(gateway.admin, 1,
                site("www.example.com", staticFiles("/"), proxy("/api/", "a")).name("官网").build());

        // 不适用于该类型的字段为 null
        assertThat(updated.getRules()).extracting(RuleResult::getPath, RuleResult::getType, RuleResult::getUpstream,
                        RuleResult::getWebsocket, RuleResult::getSpaFallback)
                .containsExactly(tuple("/", SiteRuleType.STATIC, null, null, false),
                        tuple("/api/", SiteRuleType.PROXY, "a", false, null));
        assertThat(gateway.configuredSite(1).getRules())
                .extracting(SiteRule::getType, SiteRule::isSpaFallback, SiteRule::getUpstreamId)
                .containsExactly(tuple(SiteRuleType.STATIC, false, null), tuple(SiteRuleType.PROXY, false, 1L));
    }
}
