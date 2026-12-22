package com.fairylandfuture.gateway.application.publish;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fairylandfuture.gateway.application.contract.result.system.ProxyStatus;
import com.fairylandfuture.gateway.application.testkit.FakeProxyServer.Mode;
import com.fairylandfuture.gateway.application.testkit.GatewayFixture;
import com.fairylandfuture.gateway.common.enums.ErrorCode;
import com.fairylandfuture.gateway.common.exception.DomainException;
import com.fairylandfuture.gateway.common.exception.DomainException.Type;
import com.fairylandfuture.gateway.common.exception.ProxyFileException;
import com.fairylandfuture.gateway.common.exception.ProxyRejectedException;
import com.fairylandfuture.gateway.common.exception.ProxyUnavailableException;
import com.fairylandfuture.gateway.domain.model.upstream.UpstreamDomain;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static com.fairylandfuture.gateway.application.testkit.DomainAssertions.assertRejected;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 数据、Kong 和 kong.yml 保持一致:修改怎样下发,失败时怎样回滚,自动修复怎样补上。
 * 待确认的证书见 UnconfirmedCertificateTest,排队本身见 ChangeQueueTest。
 */
class ConfigPublisherTest {

    private final GatewayFixture gateway = new GatewayFixture();
    private final ConfigPublisher publisher = gateway.publisher;

    /**
     * 开始时已经下发过一次:后端 web。
     */
    @BeforeEach
    void createBackend() {
        gateway.createUpstream("web", "web:80");
    }

    /**
     * 直接保存一个后端,不经过用例。
     */
    private long add(String name) {
        return gateway.upstreams.add(UpstreamDomain.create(name, gateway.targetPolicy.parseAll(List.of(name + ":80"))));
    }

    private List<String> saved() {
        return gateway.upstreams.findAll().stream().map(UpstreamDomain::getName).toList();
    }

    private List<String> delivered() {
        return gateway.configuration().getUpstreams().stream().map(UpstreamDomain::getName).toList();
    }

    // ---------- 修改 ----------

    @Test
    void deliversTheChangeInOneTransaction() {
        int loads = gateway.proxy.loads();
        int locks = gateway.lock.acquired();
        int commits = gateway.transaction.commits();

        long id = publisher.change(() -> add("api"));

        assertThat(id).as("返回修改的结果").isEqualTo(2);
        assertThat(delivered()).containsExactly("web", "api");
        assertThat(gateway.proxy.fileMatchesLoaded()).isTrue();
        assertThat(gateway.proxy.loads()).isEqualTo(loads + 1);
        assertThat(gateway.lock.acquired()).as("另外取一次数据库的锁").isEqualTo(locks + 1);
        assertThat(gateway.transaction.commits()).isEqualTo(commits + 1);
    }

    @Test
    void failedChangeIsRolledBackWithoutDelivery() {
        int requests = gateway.proxy.requests.get();
        IllegalStateException failure = new IllegalStateException("修改到一半");

        assertThatThrownBy(() -> publisher.change(() -> {
            add("api");
            throw failure;
        })).isSameAs(failure);

        assertThat(saved()).containsExactly("web");
        assertThat(gateway.proxy.requests).hasValue(requests);
    }

    /**
     * 重复的请求没有实际改动,不用让 Kong 重新加载全部配置。
     */
    @Test
    void doesNotDeliverWhenNothingChanged() {
        gateway.proxy.mode = Mode.UNAVAILABLE;
        int requests = gateway.proxy.requests.get();

        String result = publisher.change(() -> "没有改动", changed -> false);

        assertThat(result).isEqualTo("没有改动");
        assertThat(gateway.proxy.requests).as("Kong 不可用也不影响").hasValue(requests);
    }

    @Test
    void rollsBackWhenKongRejectsOrDoesNotAnswer() {
        String before = gateway.proxy.loadedText();

        gateway.proxy.mode = Mode.REJECT;
        assertThatThrownBy(() -> publisher.change(() -> add("api"))).isInstanceOf(ProxyRejectedException.class);
        gateway.proxy.mode = Mode.UNAVAILABLE;
        assertThatThrownBy(() -> publisher.change(() -> add("api"))).isInstanceOf(ProxyUnavailableException.class);
        gateway.proxy.mode = Mode.ACCEPT;
        gateway.proxy.tooLargeIf = configuration -> true;
        assertRejected(() -> publisher.change(() -> add("api")), Type.INVALID, ErrorCode.VALIDATION_FAILED);

        assertThat(saved()).containsExactly("web");
        assertThat(gateway.proxy.loadedText()).isEqualTo(before);
        assertThat(gateway.proxy.fileMatchesLoaded()).isTrue();

        gateway.proxy.tooLargeIf = configuration -> false;
        publisher.change(() -> add("api"));
        assertThat(delivered()).as("失败之后仍然可以修改").containsExactly("web", "api");
    }

    /**
     * 写不了 kong.yml 时,Kong 重启会加载旧的配置。调用方得到的是失败,所以数据也要回滚,Kong 由自动修复改回来。
     */
    @Test
    void rollsBackWhenTheFileCannotBeWritten() {
        String before = gateway.proxy.loadedText();
        gateway.proxy.mode = Mode.FILE_ERROR;

        assertThatThrownBy(() -> publisher.change(() -> add("api"))).isInstanceOf(ProxyFileException.class);

        assertThat(saved()).containsExactly("web");
        assertThat(gateway.proxy.loadedText()).as("Kong 已经加载").isNotEqualTo(before);
        gateway.proxy.mode = Mode.ACCEPT;
        publisher.reconcile();
        assertThat(gateway.proxy.loadedText()).isEqualTo(before);
        assertThat(gateway.proxy.fileMatchesLoaded()).isTrue();
    }

    // ---------- 排队 ----------

    /**
     * 排队的修改如果已经开始事务,Kong 响应慢时会占满数据库连接,查询和登录都要等。
     */
    @Test
    void waitingChangesHaveNotStartedTheirTransaction() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger transactions = new AtomicInteger();
        // MemoryTransaction.begun() 要等前一个事务结束才增加,看不出已经在等的事务,所以在进入时计数
        ConfigPublisher counted = new ConfigPublisher(new TransactionTemplate() {
            @Override
            public <T> T execute(TransactionCallback<T> action) {
                transactions.incrementAndGet();
                return gateway.transaction.execute(action);
            }
        }, gateway.lock, gateway.constraints, gateway.upstreams, gateway.sites, gateway.siteKeys, gateway.certificates,
                gateway.plugins, gateway.pluginResolver, gateway.adminHost, gateway.proxy);
        try (var pool = Executors.newFixedThreadPool(5)) {
            Future<?> slow = pool.submit(() -> counted.change(() -> {
                entered.countDown();
                awaitUninterruptibly(release);
                return add("slow");
            }));
            try {
                assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
                CountDownLatch submitted = new CountDownLatch(4);
                List<? extends Future<?>> waiting = IntStream.range(0, 4).mapToObj(i -> pool.submit(() -> {
                    submitted.countDown();
                    return counted.change(() -> add("waiting-" + i));
                })).toList();
                assertThat(submitted.await(10, TimeUnit.SECONDS)).isTrue();
                Thread.sleep(100); // 都已经开始等待

                assertThat(transactions).as("只有正在执行的那一个").hasValue(1);
                release.countDown();
                slow.get(10, TimeUnit.SECONDS);
                for (Future<?> change : waiting) {
                    change.get(10, TimeUnit.SECONDS);
                }
            } finally {
                release.countDown();
            }
        }
        assertThat(delivered()).hasSize(6).startsWith("web", "slow");
    }

    private static void awaitUninterruptibly(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    // ---------- 自动修复 ----------

    @Test
    void reconcileUndoesConfigThatLoadedDespiteTheError() {
        String before = gateway.proxy.loadedText();
        gateway.proxy.mode = Mode.ERROR_AFTER_LOADING;
        assertThatThrownBy(() -> publisher.change(() -> add("api"))).isInstanceOf(ProxyUnavailableException.class);
        assertThat(gateway.proxy.loadedText()).as("超时了,但实际已经生效").isNotEqualTo(before);

        gateway.proxy.mode = Mode.ACCEPT;
        publisher.reconcile();

        assertThat(gateway.proxy.loadedText()).isEqualTo(before);
        assertThat(saved()).containsExactly("web");
    }

    /**
     * Kong 加载之后、数据库提交之前断电或断开连接:Kong 的配置比数据新。
     */
    @Test
    void reconcileUndoesConfigWhoseCommitFailed() {
        String before = gateway.proxy.loadedText();
        IllegalStateException lost = new IllegalStateException("数据库连接断开");
        gateway.transaction.failNextCommit(lost);
        assertThatThrownBy(() -> publisher.change(() -> add("api"))).isSameAs(lost);
        assertThat(gateway.proxy.loadedText()).isNotEqualTo(before);

        publisher.reconcile();

        assertThat(gateway.proxy.loadedText()).isEqualTo(before);
        assertThat(gateway.proxy.fileMatchesLoaded()).isTrue();
    }

    @Test
    void reconcileRestoresKongAndFile() {
        String expected = gateway.proxy.loadedText();
        gateway.proxy.replaceLoaded(null);
        gateway.proxy.deleteFile();

        publisher.reconcile();

        assertThat(gateway.proxy.loadedText()).isEqualTo(expected);
        assertThat(gateway.proxy.fileMatchesLoaded()).isTrue();
    }

    @Test
    void reconcileDoesNothingWhenInSync() {
        int requests = gateway.proxy.requests.get();

        publisher.reconcile();
        publisher.reconcile();

        assertThat(gateway.proxy.requests).hasValue(requests);
    }

    /**
     * 自动修复每隔一段时间运行一次,Kong 正在重启时等下一次就好,不能当作程序出错。
     */
    @Test
    void reconcileOnlyWarnsWhileKongIsDown() {
        String expected = gateway.proxy.loadedText();
        gateway.proxy.replaceLoaded(null);
        gateway.proxy.mode = Mode.UNAVAILABLE;
        Logger logger = (Logger) LoggerFactory.getLogger(ConfigPublisher.class);
        ListAppender<ILoggingEvent> logged = new ListAppender<>();
        logged.start();
        logger.addAppender(logged);
        try {
            publisher.reconcile();
        } finally {
            logger.detachAppender(logged);
        }
        assertThat(logged.list).extracting(ILoggingEvent::toString)
                .containsExactly("[WARN] 无法连接 Kong,稍后重试:读取状态失败");

        gateway.proxy.mode = Mode.ACCEPT;
        publisher.reconcile();
        assertThat(gateway.proxy.loadedText()).isEqualTo(expected);
    }

    /**
     * 除了连不上和排队超时,其他错误等下一次也不会好,要让定时任务记录下来。
     */
    @Test
    void reconcileReportsErrorsThatWaitingWillNotFix() {
        gateway.proxy.replaceLoaded(null);
        gateway.proxy.tooLargeIf = configuration -> true;
        assertRejected(publisher::reconcile, Type.INVALID, ErrorCode.VALIDATION_FAILED);
        gateway.proxy.tooLargeIf = configuration -> false;
        gateway.proxy.mode = Mode.REJECT;
        assertThatThrownBy(publisher::reconcile).isInstanceOf(ProxyRejectedException.class)
                .isNotInstanceOf(DomainException.class);
    }

    // ---------- 状态 ----------

    @Test
    void statusComparesKongWithTheData() {
        assertStatus(true, true);

        gateway.proxy.replaceLoaded(null);
        assertStatus(true, false);

        gateway.proxy.mode = Mode.UNAVAILABLE;
        assertStatus(false, false);

        gateway.proxy.mode = Mode.ACCEPT;
        publisher.reconcile();
        assertStatus(true, true);
    }

    private void assertStatus(boolean reachable, boolean inSync) {
        ProxyStatus status = publisher.status();
        assertThat(status.isReachable()).as("reachable").isEqualTo(reachable);
        assertThat(status.isInSync()).as("inSync").isEqualTo(inSync);
    }
}
