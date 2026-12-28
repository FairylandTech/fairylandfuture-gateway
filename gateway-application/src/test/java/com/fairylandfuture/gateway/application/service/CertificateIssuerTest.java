package com.fairylandfuture.gateway.application.service;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import com.fairylandfuture.gateway.application.testkit.GatewayFixture;
import com.fairylandfuture.gateway.application.testkit.Rows.CertificateRow;
import com.fairylandfuture.gateway.common.enums.CertificateState;
import com.fairylandfuture.gateway.common.support.Pem;
import com.fairylandfuture.gateway.common.trace.Trace;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.CertificateStatus;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.IssuedCertificate;
import com.fairylandfuture.gateway.domain.repository.CertificateRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static com.fairylandfuture.gateway.application.testkit.Commands.proxy;
import static com.fairylandfuture.gateway.application.testkit.Commands.site;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

/**
 * 后台签发和续期证书:什么时候申请,失败后等多久,一个域名出错不影响其他域名。
 * 证书机构是替身,ACME 协议由 gateway-infrastructure 的 AcmeCertificateAuthorityTest 负责。
 */
class CertificateIssuerTest {

    private static final String DOMAIN = "a.example.com";
    private static final String BAD = "bad.example.com";

    private final GatewayFixture gateway = new GatewayFixture();
    private final CertificateIssuer issuer = gateway.certificateIssuer;

    private static Instant in(Duration duration) {
        return Instant.now().plus(duration);
    }

    private static Instant ago(Duration duration) {
        return Instant.now().minus(duration);
    }

    /**
     * 后台线程什么时候结束从外面看不到,只能等它留下的结果。
     */
    private static void waitUntil(BooleanSupplier condition) throws InterruptedException {
        Instant deadline = in(Duration.ofSeconds(10));
        while (!condition.getAsBoolean()) {
            assertThat(Instant.now()).as("等了 10 秒还没有发生").isBefore(deadline);
            Thread.sleep(5);
        }
    }

    @BeforeEach
    void createBackend() {
        gateway.createUpstream("a", "a:80");
    }

    @Test
    void issuesCertificateAndDeliversIt() {
        gateway.authority.validity = Duration.ofDays(30);
        gateway.createSite(DOMAIN, "/", "a");
        assertThat(gateway.certificateService.list(1)).singleElement().satisfies(pending -> {
            assertThat(pending.getDomain()).isEqualTo(DOMAIN);
            assertThat(pending.getState()).isEqualTo(CertificateState.PENDING);
        });
        assertThat(gateway.configuration().getCertificates()).isEmpty();

        issuer.runOnce();

        CertificateRow row = row(DOMAIN);
        X509Certificate leaf = Pem.parseCertificate(row.chain);
        assertThat(gateway.certificateService.list(1)).singleElement().satisfies(active -> {
            assertThat(active.getState()).isEqualTo(CertificateState.ACTIVE);
            assertThat(active.getLastError()).isNull();
            assertThat(active.getExpiresAt()).as("到期时间取自证书").isEqualTo(leaf.getNotAfter().toInstant())
                    .isCloseTo(in(Duration.ofDays(30)), within(1, ChronoUnit.MINUTES));
        });
        assertThat(gateway.configuration().getCertificates()).singleElement().satisfies(delivered -> {
            assertThat(delivered.getDomain()).isEqualTo(DOMAIN);
            assertThat(delivered.getChain()).isEqualTo(row.chain);
            assertThat(delivered.getPrivateKey()).isEqualTo(row.privateKey);
        });
        assertThat(row.directory).as("记下是哪个证书机构签发的").isEqualTo(gateway.authority.directory);
        assertThat(row.lastAttemptAt).isCloseTo(Instant.now(), within(1, ChronoUnit.MINUTES));
        assertThat(unconfirmed()).as("Kong 已经接受").isZero();
        assertThat(issued()).containsExactly(DOMAIN);
        assertThat(gateway.authority.replaced()).as("第一次签发没有要替换的证书").isEmpty();
    }

    @Test
    void oneFailingDomainDoesNotAffectOthers() {
        gateway.authority.unreachable.add(BAD);
        createSite(BAD, DOMAIN);

        issuer.runOnce();

        assertThat(gateway.certificates.findStatuses(1)).satisfiesExactly(
                bad -> {
                    assertThat(bad.getState()).isEqualTo(CertificateState.FAILED);
                    assertThat(bad.getLastError()).contains("Connection refused");
                    assertThat(bad.getNextAttemptAt()).isCloseTo(in(Duration.ofMinutes(15)), within(1, ChronoUnit.MINUTES));
                },
                good -> assertThat(good.getState()).isEqualTo(CertificateState.ACTIVE));
        // 没有证书的域名继续允许 HTTP:下发的配置里只有签发成功的那一张,KongConfigRenderer 只为有证书的域名强制 HTTPS
        assertThat(gateway.configuration().getCertificates()).extracting(IssuedCertificate::getDomain)
                .containsExactly(DOMAIN);
    }

    @Test
    void waitsLongerAfterEachFailure() {
        gateway.authority.unreachable.add(DOMAIN);
        gateway.createSite(DOMAIN, "/", "a");
        issuer.runOnce();
        issuer.runOnce(); // 还没到重试时间
        assertThat(gateway.certificates.countFailures(DOMAIN)).isEqualTo(1);
        assertThat(status().getNextAttemptAt()).isCloseTo(in(Duration.ofMinutes(15)), within(1, ChronoUnit.MINUTES));

        for (Duration wait : List.of(Duration.ofHours(1), Duration.ofHours(6), Duration.ofHours(24), Duration.ofHours(24))) {
            makeDue();
            issuer.runOnce();
            assertThat(status().getNextAttemptAt()).isCloseTo(in(wait), within(1, ChronoUnit.MINUTES));
        }
        assertThat(gateway.certificates.countFailures(DOMAIN)).isEqualTo(5);

        gateway.authority.unreachable.clear();
        makeDue();
        issuer.runOnce();
        assertThat(status().getState()).isEqualTo(CertificateState.ACTIVE);
        assertThat(gateway.certificates.countFailures(DOMAIN)).as("签发成功后重新计数").isZero();
    }

    @Test
    void renewsWhenDue() {
        gateway.createSite(DOMAIN, "/", "a");
        issuer.runOnce();
        String first = row(DOMAIN).chain;
        assertThat(status().getNextAttemptAt()).isBetween(gateway.authority.renewalStart, gateway.authority.renewalEnd);
        issuer.runOnce();
        assertThat(issued()).as("没到时间不续期").hasSize(1);

        makeDue();
        issuer.runOnce();

        assertThat(issued()).containsExactly(DOMAIN, DOMAIN);
        assertThat(gateway.authority.replaced()).as("续期时告诉证书机构要替换哪一张").singleElement()
                .isEqualTo(Pem.parseCertificate(first));
        assertThat(gateway.configuration().getCertificates()).singleElement()
                .satisfies(delivered -> assertThat(delivered.getChain()).isEqualTo(row(DOMAIN).chain).isNotEqualTo(first));
        assertThat(unconfirmed()).as("Kong 已经接受,不再保留旧证书").isZero();
    }

    @Test
    void keepsOldCertificateWhenRenewalFails() {
        gateway.createSite(DOMAIN, "/", "a");
        issuer.runOnce();
        String before = gateway.proxy.loadedText();
        String chain = row(DOMAIN).chain;
        gateway.authority.unreachable.add(DOMAIN);
        makeDue();

        issuer.runOnce();

        assertThat(gateway.proxy.loadedText()).isEqualTo(before);
        assertThat(row(DOMAIN).chain).isEqualTo(chain);
        assertThat(status().getState()).isEqualTo(CertificateState.ACTIVE);
        assertThat(status().getLastError()).contains("Connection refused");
        assertThat(status().getNextAttemptAt()).isCloseTo(in(Duration.ofMinutes(15)), within(1, ChronoUnit.MINUTES));
    }

    @Test
    void failedRenewalDoesNotAffectOtherDomains() {
        createSite(BAD, DOMAIN);
        issuer.runOnce();
        gateway.authority.unreachable.add(BAD);
        makeDue();

        issuer.runOnce();

        assertThat(gateway.certificates.findStatuses(1)).extracting(CertificateStatus::getLastError)
                .satisfiesExactly(bad -> assertThat(bad).contains("Connection refused"), good -> assertThat(good).isNull());
        assertThat(issued()).hasSize(3);
        assertThat(gateway.configuration().getCertificates()).hasSize(2);
    }

    @Test
    void renewsEarlyWhenCertificateAuthorityAsks() {
        gateway.createSite(DOMAIN, "/", "a");
        issuer.runOnce();
        gateway.authority.renewalStart = ago(Duration.ofHours(2));
        gateway.authority.renewalEnd = ago(Duration.ofHours(1));
        issuer.runOnce();
        assertThat(issued()).as("12 小时内不重复查询").hasSize(1);

        row(DOMAIN).renewalCheckedAt = ago(Duration.ofHours(13));
        issuer.runOnce();
        issuer.runOnce();

        assertThat(issued()).as("新证书不会马上又续期").hasSize(2);
        assertThat(status().getNextAttemptAt()).as("证书机构建议立即续期时,也要等到下次查询之后")
                .isCloseTo(in(Duration.ofHours(12)), within(1, ChronoUnit.MINUTES));
    }

    /**
     * 证书机构不支持查询续期时间,或者查询出错,都不能影响签发和已经定好的续期时间。
     */
    @Test
    void plansRenewalByValidityWhenTheAuthorityGivesNoTime() {
        gateway.createSite(DOMAIN, "/", "a");
        gateway.authority.renewalStart = null;
        issuer.runOnce();
        assertThat(status().getNextAttemptAt()).as("剩余三分之一有效期时续期")
                .isCloseTo(in(Duration.ofDays(60)), within(1, ChronoUnit.MINUTES));

        gateway.authority.renewalInfoFails = true;
        makeDue();
        issuer.runOnce();
        assertThat(issued()).as("查询出错不算签发失败").hasSize(2);
        assertThat(status().getLastError()).isNull();
        assertThat(status().getNextAttemptAt()).isCloseTo(in(Duration.ofDays(60)), within(1, ChronoUnit.MINUTES));

        Instant planned = status().getNextAttemptAt();
        row(DOMAIN).renewalCheckedAt = ago(Duration.ofHours(13));
        issuer.runOnce();
        assertThat(status().getNextAttemptAt()).as("定期查询出错时沿用原计划").isEqualTo(planned);
        assertThat(row(DOMAIN).renewalCheckedAt).as("12 小时后再查,不是每一轮都查")
                .isCloseTo(Instant.now(), within(1, ChronoUnit.MINUTES));
    }

    @Test
    void reissuesAfterSwitchingCertificateAuthority() {
        gateway.createSite(DOMAIN, "/", "a");
        issuer.runOnce();
        switchCertificateAuthority();

        issuer.runOnce();

        assertThat(issued()).hasSize(2);
        assertThat(gateway.authority.replaced()).as("旧证书不属于当前机构").isEmpty();
        assertThat(row(DOMAIN).directory).isEqualTo("acme://production");
    }

    /**
     * 申请前已经推迟了下次时间,更换证书机构后也要遵守:申请途中重启,不能马上再申请。
     */
    @Test
    void restartDuringReissueAfterSwitchingCertificateAuthorityWaits() {
        gateway.createSite(DOMAIN, "/", "a");
        issuer.runOnce();
        switchCertificateAuthority();
        gateway.authority.beforeIssue = domain -> {
            throw new ProcessKilled();
        };
        assertThatThrownBy(issuer::runOnce).isInstanceOf(ProcessKilled.class);
        gateway.authority.beforeIssue = domain -> {
        };
        CertificateIssuer restarted = gateway.restart().certificateIssuer;

        restarted.runOnce();
        assertThat(issued()).as("15 分钟内不再申请").hasSize(1);

        passMinutes(16);
        restarted.runOnce();
        assertThat(issued()).hasSize(2);
        assertThat(status().getState()).isEqualTo(CertificateState.ACTIVE);
        assertThat(row(DOMAIN).directory).isEqualTo("acme://production");
    }

    /**
     * 进程在申请途中反复崩溃时,不能每次启动都去请求证书机构。
     */
    @Test
    void postponesTheNextAttemptBeforeAskingTheAuthority() {
        gateway.createSite(DOMAIN, "/", "a");
        List<String> seen = new CopyOnWriteArrayList<>();
        gateway.authority.beforeIssue = domain -> {
            CertificateRow row = row(domain);
            assertThat(row.lastAttemptAt).isCloseTo(Instant.now(), within(1, ChronoUnit.MINUTES));
            assertThat(row.nextAttemptAt).isCloseTo(in(Duration.ofMinutes(15)), within(1, ChronoUnit.MINUTES));
            seen.add(domain);
        };

        issuer.runOnce();

        assertThat(seen).containsExactly(DOMAIN);
    }

    @Test
    void respectsRetryAfterWhenRateLimited() {
        gateway.authority.rateLimited = true;
        gateway.createSite(DOMAIN, "/", "a");

        issuer.runOnce();

        assertThat(status().getState()).isEqualTo(CertificateState.FAILED);
        assertThat(status().getLastError()).contains("too many certificates");
        assertThat(status().getNextAttemptAt()).isCloseTo(in(Duration.ofDays(2)), within(1, ChronoUnit.MINUTES));
    }

    /**
     * 大量域名一起签发时会多次遇到频率限制,不能因此越等越久。
     */
    @Test
    void repeatedRateLimitsDoNotIncreaseTheDelay() {
        gateway.authority.rateLimited = true;
        gateway.authority.retryAfter = Duration.ofMinutes(1);
        gateway.createSite(DOMAIN, "/", "a");
        for (int i = 0; i < 4; i++) {
            makeDue();
            issuer.runOnce();
            assertThat(status().getNextAttemptAt()).isCloseTo(in(Duration.ofMinutes(15)), within(1, ChronoUnit.MINUTES));
        }
    }

    /**
     * 前面的域名签发要几分钟,轮到后面的域名时它可能已经被移除。
     */
    @Test
    void domainRemovedDuringTheRunIsSkipped() {
        createSite(DOMAIN, "b.example.com");
        gateway.authority.beforeIssue = domain -> {
            if (domain.equals(DOMAIN)) {
                gateway.siteHostService.remove(1, "b.example.com");
            }
        };

        issuer.runOnce();

        assertThat(issued()).containsExactly(DOMAIN);
        assertThat(gateway.database.certificates.rows()).extracting(row -> row.domain).containsExactly(DOMAIN);
    }

    @Test
    void unexpectedErrorsAreRecordedWithoutDetails() {
        createSite(BAD, DOMAIN);
        gateway.authority.beforeIssue = domain -> {
            if (domain.equals(BAD)) {
                throw new IllegalStateException("secret-internal-detail");
            }
        };

        issuer.runOnce();

        assertThat(gateway.certificates.findStatuses(1)).satisfiesExactly(
                bad -> {
                    assertThat(bad.getState()).isEqualTo(CertificateState.FAILED);
                    assertThat(bad.getLastError()).as("调用方能看到这段文字,不带异常的内容")
                            .isEqualTo("内部错误,详情见 manager 日志");
                    assertThat(bad.getNextAttemptAt()).isCloseTo(in(Duration.ofMinutes(15)), within(1, ChronoUnit.MINUTES));
                },
                good -> assertThat(good.getState()).isEqualTo(CertificateState.ACTIVE));
    }

    @Test
    void interruptedIssuanceIsRecordedAndStaysInterrupted() {
        gateway.createSite(DOMAIN, "/", "a");
        gateway.authority.beforeIssue = domain -> {
            throw new InterruptedException();
        };

        issuer.runOnce();

        // 先清掉中断标志再断言,免得影响之后的测试
        boolean interrupted = Thread.interrupted();
        assertThat(interrupted).as("中断要留给调用方处理").isTrue();
        assertThat(status().getLastError()).isEqualTo("签发被中断");
    }

    // ---------- 在后台运行 ----------

    @Test
    void backgroundRunHasItsOwnTraceId() throws InterruptedException {
        gateway.createSite(DOMAIN, "/", "a");
        try (CapturedLogs logs = new CapturedLogs(); var _ = Trace.start()) {
            issuer.runInBackground();
            waitUntil(() -> logs.has(DOMAIN + " 的证书已签发"));

            String first = logs.traceIdOf("开始申请 " + DOMAIN + " 的证书");
            assertThat(first).matches("[0-9a-f]{32}").isNotEqualTo(Trace.currentId());
            assertThat(logs.traceIdOf(DOMAIN + " 的证书已签发")).isEqualTo(first);
            assertThat(logs.traceIdsOfThread("certificates")).as("这一轮的每行日志,包括下发配置的").hasSizeGreaterThan(2)
                    .containsOnly(first);

            makeDue();
            waitUntil(() -> {
                issuer.runInBackground();
                return logs.has("开始续期 " + DOMAIN + " 的证书");
            });
            assertThat(logs.traceIdOf("开始续期 " + DOMAIN + " 的证书")).as("每一轮各有一个")
                    .matches("[0-9a-f]{32}").isNotEqualTo(first);
        }
    }

    /**
     * 签发可能要几分钟,定时任务每隔十几秒触发一次。上一轮没有结束时再开一轮,两轮会为同一个域名各申请一次。
     */
    @Test
    void backgroundRunsDoNotOverlap() throws InterruptedException {
        createSite(DOMAIN, "b.example.com");
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        gateway.authority.beforeIssue = domain -> {
            if (domain.equals(DOMAIN)) {
                started.countDown();
                release.await();
            }
        };
        issuer.runInBackground();
        assertThat(started.await(10, TimeUnit.SECONDS)).isTrue();

        issuer.runInBackground();
        // 如果第二轮开始了,这段时间足够它签发 b.example.com
        Thread.sleep(200);
        release.countDown();
        waitUntil(() -> issued().contains("b.example.com"));

        assertThat(issued()).containsExactly(DOMAIN, "b.example.com");
    }

    @Test
    void doesNothingUntilTermsAreAgreed() throws InterruptedException {
        gateway.authority.termsAgreed = false;
        gateway.createSite(DOMAIN, "/", "a");
        try (CapturedLogs logs = new CapturedLogs()) {
            issuer.logStatus();
            assertThat(logs.levelOf("没有启用证书签发")).isEqualTo(Level.WARN);

            issuer.runInBackground();
            Thread.sleep(200);
            assertThat(issued()).isEmpty();
            assertThat(gateway.database.certificates.size()).as("连记录都不建立").isZero();

            gateway.authority.termsAgreed = true;
            issuer.logStatus();
            assertThat(logs.levelOf("证书机构:" + gateway.authority.directory)).isEqualTo(Level.INFO);
            issuer.runInBackground();
            waitUntil(() -> issued().contains(DOMAIN));
        }
    }

    /**
     * 一轮出错(例如数据库连不上)只记日志,下一轮照常运行。
     */
    @Test
    void failedRunIsLoggedAndTheNextOneStillStarts() throws InterruptedException {
        gateway.createSite(DOMAIN, "/", "a");
        AtomicInteger runs = new AtomicInteger();
        CertificateIssuer failingOnce = new CertificateIssuer(failingFirstRun(runs), gateway.authority,
                gateway.publisher, gateway.adminHost, gateway.dnsPolicy, gateway.resolver);
        try (CapturedLogs logs = new CapturedLogs()) {
            failingOnce.runInBackground();
            waitUntil(() -> logs.has("证书任务出错,稍后重试"));
            assertThat(logs.levelOf("证书任务出错,稍后重试")).isEqualTo(Level.ERROR);
            assertThat(logs.traceIdOf("证书任务出错,稍后重试")).matches("[0-9a-f]{32}");
            assertThat(issued()).isEmpty();

            waitUntil(() -> {
                failingOnce.runInBackground();
                return issued().contains(DOMAIN);
            });
        }
        assertThat(runs.get()).isGreaterThanOrEqualTo(2);
    }

    /**
     * 第一轮一开始就出错的证书仓储,之后与原来的相同。
     */
    private CertificateRepository failingFirstRun(AtomicInteger runs) {
        return (CertificateRepository) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{CertificateRepository.class}, (proxy, method, args) -> {
                    if (method.getName().equals("createMissing") && runs.getAndIncrement() == 0) {
                        throw new IllegalStateException("数据库连不上");
                    }
                    try {
                        return method.invoke(gateway.certificates, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }

    private void createSite(String... domains) {
        gateway.createSite(site(domains[0], proxy("/", "a")).domains(List.of(domains)).build());
    }

    private CertificateRow row(String domain) {
        return gateway.database.certificate(domain);
    }

    private CertificateStatus status() {
        return gateway.certificates.findStatus(DOMAIN).orElseThrow();
    }

    private List<String> issued() {
        return gateway.authority.issued();
    }

    /**
     * 还在等 Kong 确认,或者确认后没有清掉旧证书的记录数。
     */
    private long unconfirmed() {
        return gateway.database.certificates.stream().filter(row -> row.unconfirmed || row.previousChain != null).count();
    }

    private void makeDue() {
        gateway.database.certificates.rows().forEach(row -> row.nextAttemptAt = Instant.now());
    }

    /**
     * 换到另一个证书机构,像从测试环境换到正式环境。原来的证书是一段时间以前申请的。
     */
    private void switchCertificateAuthority() {
        gateway.authority.directory = "acme://production";
        gateway.database.certificates.rows().forEach(row -> row.lastAttemptAt = ago(Duration.ofHours(1)));
    }

    /**
     * 相当于过去了几分钟:上次申请和下次申请的时间都提前。
     */
    private void passMinutes(int minutes) {
        gateway.database.certificates.rows().forEach(row -> {
            row.lastAttemptAt = row.lastAttemptAt.minus(Duration.ofMinutes(minutes));
            row.nextAttemptAt = row.nextAttemptAt.minus(Duration.ofMinutes(minutes));
        });
    }

    /**
     * 进程在这里被杀掉:不是 Exception,签发的代码不会把它当作一次失败记下来。
     */
    private static final class ProcessKilled extends Error {
    }

    /**
     * manager 在这期间写的日志,以及每一行所在的 trace id。
     * trace id 只有写日志的线程里才读得到,所以在 append 里取出来,不保存事件本身。
     */
    private static final class CapturedLogs extends AppenderBase<ILoggingEvent> implements AutoCloseable {

        /**
         * 与 application.yml 的 logging.pattern.correlation 里的名字相同。
         */
        private static final String TRACE_ID = "traceId";

        private final Logger logger = (Logger) LoggerFactory.getLogger("com.fairylandfuture.gateway");
        private final List<Line> lines = new CopyOnWriteArrayList<>();

        private CapturedLogs() {
            setContext(logger.getLoggerContext());
            start();
            logger.addAppender(this);
        }

        @Override
        protected void append(ILoggingEvent event) {
            lines.add(new Line(event.getLevel(), event.getThreadName(), event.getFormattedMessage(),
                    event.getMDCPropertyMap().get(TRACE_ID)));
        }

        private boolean has(String text) {
            return lines.stream().anyMatch(line -> line.message.contains(text));
        }

        private String traceIdOf(String text) {
            return line(text).traceId;
        }

        private Level levelOf(String text) {
            return line(text).level;
        }

        private List<String> traceIdsOfThread(String thread) {
            return lines.stream().filter(line -> line.thread.equals(thread)).map(line -> line.traceId).toList();
        }

        /**
         * 包含指定内容的唯一一行。
         */
        private Line line(String text) {
            List<Line> found = lines.stream().filter(line -> line.message.contains(text)).toList();
            assertThat(found).as(text).hasSize(1);
            return found.getFirst();
        }

        @Override
        public void close() {
            logger.detachAppender(this);
            stop();
        }
    }

    private static final class Line {

        private final Level level;
        private final String thread;
        private final String message;
        private final String traceId;

        private Line(Level level, String thread, String message, String traceId) {
            this.level = level;
            this.thread = thread;
            this.message = message;
            this.traceId = traceId;
        }
    }
}
