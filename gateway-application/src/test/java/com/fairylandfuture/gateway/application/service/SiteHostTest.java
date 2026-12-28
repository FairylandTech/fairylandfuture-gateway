package com.fairylandfuture.gateway.application.service;

import com.fairylandfuture.gateway.application.contract.command.SiteCommand;
import com.fairylandfuture.gateway.application.contract.result.site.DomainBindResult;
import com.fairylandfuture.gateway.application.contract.result.site.SiteResult;
import com.fairylandfuture.gateway.application.contract.shared.CurrentUser;
import com.fairylandfuture.gateway.application.testkit.FakeProxyServer.Mode;
import com.fairylandfuture.gateway.application.testkit.GatewayFixture;
import com.fairylandfuture.gateway.common.enums.DomainBindStatus;
import com.fairylandfuture.gateway.common.enums.ErrorCode;
import com.fairylandfuture.gateway.common.exception.DomainException.Type;
import com.fairylandfuture.gateway.common.exception.ProxyUnavailableException;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.IssuedCertificate;
import com.fairylandfuture.gateway.domain.model.site.valueobject.DomainName;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;

import static com.fairylandfuture.gateway.application.testkit.Commands.site;
import static com.fairylandfuture.gateway.application.testkit.Commands.staticFiles;
import static com.fairylandfuture.gateway.application.testkit.DomainAssertions.assertRejected;
import static com.fairylandfuture.gateway.common.enums.DomainBindStatus.ADDED;
import static com.fairylandfuture.gateway.common.enums.DomainBindStatus.CONFLICT;
import static com.fairylandfuture.gateway.common.enums.DomainBindStatus.EXISTS;
import static com.fairylandfuture.gateway.common.enums.DomainBindStatus.INVALID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

/**
 * 单独增加、移除和移动域名。站点 1 是 alice 的,只有 a.example.com。
 * 来源站点是不是调用方的,由接口层检查(gateway-interfaces 的 EndpointAccessTest),这里只有目标站点的检查。
 */
class SiteHostTest {

    private final GatewayFixture gateway = new GatewayFixture();
    private CurrentUser alice;
    private CurrentUser bob;

    private static SiteCommand staticSite(String name, List<String> domains) {
        return site(domains.getFirst(), staticFiles("/aaaa")).name(name).domains(domains).build();
    }

    private static SiteCommand staticSite(String... domains) {
        return staticSite("站点", List.of(domains));
    }

    private static List<String> many(String prefix, int count) {
        return IntStream.range(0, count).mapToObj(i -> prefix + i + ".example.com").toList();
    }

    private static List<DomainBindStatus> statuses(List<DomainBindResult> results) {
        return results.stream().map(DomainBindResult::getStatus).toList();
    }

    @BeforeEach
    void createUsers() {
        alice = gateway.createUser("alice");
        bob = gateway.createUser("bob");
        gateway.siteService.create(alice, staticSite("a.example.com"));
    }

    private List<String> domains(long siteId) {
        return gateway.siteService.get(siteId).getDomains();
    }

    /**
     * Kong 当前的配置里站点的域名。
     */
    private List<String> deliveredDomains(long siteId) {
        return gateway.configuredSite(siteId).getDomains().stream().map(DomainName::getValue).toList();
    }

    // ---------- 增加 ----------

    @Test
    void addsDomainsAndReportsEachResult() {
        gateway.siteService.create(bob, staticSite("taken.example.com"));
        gateway.audit.clear();

        List<DomainBindResult> results = gateway.siteHostService.add(1, List.of("New.example.com", "a.example.com",
                "taken.example.com", "bad_name", "new.example.com", "例子.中国", ""));

        // 被占用时不说是谁的站点
        assertThat(results).extracting(DomainBindResult::getInput, DomainBindResult::getDomain,
                        DomainBindResult::getStatus, DomainBindResult::getMessage)
                .containsExactly(
                        tuple("New.example.com", "new.example.com", ADDED, null),
                        tuple("a.example.com", "a.example.com", EXISTS, "域名已在本站点"),
                        tuple("taken.example.com", "taken.example.com", CONFLICT, "域名已被其他站点占用"),
                        tuple("bad_name", null, INVALID, "域名格式不正确:bad_name"),
                        tuple("new.example.com", "new.example.com", EXISTS, "域名已在本站点"),
                        tuple("例子.中国", "xn--fsqu00a.xn--fiqs8s", ADDED, null),
                        tuple("", null, INVALID, "域名格式不正确:"));
        assertThat(domains(1)).containsExactly("a.example.com", "new.example.com", "xn--fsqu00a.xn--fiqs8s");
        assertThat(deliveredDomains(1)).containsExactly("a.example.com", "new.example.com", "xn--fsqu00a.xn--fiqs8s");
        assertThat(domains(2)).containsExactly("taken.example.com");
        assertThat(gateway.audit.notes()).containsExactly("站点 站点,添加域名 new.example.com、xn--fsqu00a.xn--fiqs8s");
    }

    @Test
    void repeatingTheSameRequestDoesNotReloadKong() {
        List<String> batch = many("b", 200);
        assertThat(statuses(gateway.siteHostService.add(1, batch))).containsOnly(ADDED);
        int requests = gateway.proxy.requests.get();
        gateway.audit.clear();

        assertThat(statuses(gateway.siteHostService.add(1, batch))).containsOnly(EXISTS);
        gateway.siteHostService.remove(1, "missing.example.com");

        assertThat(gateway.proxy.requests.get()).isEqualTo(requests);
        assertThat(gateway.audit.notes()).as("没有改动时操作日志里没有说明").isEmpty();
        assertThat(domains(1)).hasSize(201);
    }

    @Test
    void addsNothingWhenLimitIsExceeded() {
        gateway.siteHostService.add(1, many("b", 998));

        assertRejected(() -> gateway.siteHostService.add(1, List.of("c1.example.com", "c2.example.com")),
                Type.INVALID, ErrorCode.DOMAIN_LIMIT_EXCEEDED)
                .satisfies(e -> assertThat(e.getDetails()).isEqualTo(Map.of("limit", 1000, "count", 1001)));
        assertThat(domains(1)).as("超过上限时一个都不增加").hasSize(999);

        assertThat(statuses(gateway.siteHostService.add(1, List.of("c1.example.com")))).containsExactly(ADDED);
        assertRejected(() -> gateway.siteHostService.add(1, List.of("c2.example.com")),
                Type.INVALID, ErrorCode.DOMAIN_LIMIT_EXCEEDED);
        assertThat(statuses(gateway.siteHostService.add(1, List.of("b1.example.com")))).as("已有的不计入")
                .containsExactly(EXISTS);
        assertThat(domains(1)).hasSize(1000);

        // 新建和修改站点用的是同一个上限
        assertRejected(() -> gateway.siteService.create(alice, staticSite("站点", many("d", 1001))),
                Type.INVALID, ErrorCode.DOMAIN_LIMIT_EXCEEDED);
        assertRejected(() -> gateway.siteService.update(alice, 1, staticSite("站点", many("d", 1001))),
                Type.INVALID, ErrorCode.DOMAIN_LIMIT_EXCEEDED);
        assertThat(gateway.siteService.create(alice, staticSite("站点", many("d", 1000))).getDomains()).hasSize(1000);
    }

    @Test
    void rollsBackWhenKongFails() {
        gateway.siteService.create(alice, staticSite("c.example.com"));
        gateway.proxy.mode = Mode.UNAVAILABLE;

        assertThatThrownBy(() -> gateway.siteHostService.add(1, List.of("b.example.com")))
                .isInstanceOf(ProxyUnavailableException.class);
        assertThatThrownBy(() -> gateway.siteHostService.remove(1, "a.example.com"))
                .isInstanceOf(ProxyUnavailableException.class);
        assertThatThrownBy(() -> gateway.siteHostService.move(alice, 1, 2, List.of("a.example.com")))
                .isInstanceOf(ProxyUnavailableException.class);

        assertThat(domains(1)).containsExactly("a.example.com");
        assertThat(domains(2)).containsExactly("c.example.com");
    }

    /**
     * 同时增加和移除不同的域名,每个修改都要保留。站点要在轮到自己之后才读取,否则读到的是别的修改之前的域名。
     */
    @Test
    void concurrentChangesAreNotLost() throws Exception {
        gateway.siteHostService.add(1, many("old", 8));
        // Kong 慢一点,让其他修改排队
        gateway.proxy.delay = Duration.ofMillis(5);
        List<Callable<List<DomainBindResult>>> tasks = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            String number = String.valueOf(i);
            tasks.add(() -> gateway.siteHostService.add(1, List.of("new" + number + ".example.com",
                    "shared.example.com")));
            tasks.add(() -> {
                gateway.siteHostService.remove(1, "old" + number + ".example.com");
                return List.of();
            });
        }
        List<DomainBindResult> results;
        try (var pool = Executors.newFixedThreadPool(8)) {
            results = pool.invokeAll(tasks).stream().map(Future::resultNow).flatMap(List::stream).toList();
        }

        List<String> expected = new ArrayList<>(many("new", 8));
        expected.addAll(List.of("a.example.com", "shared.example.com"));
        assertThat(domains(1)).containsExactlyInAnyOrderElementsOf(expected);
        assertThat(deliveredDomains(1)).as("最后一次下发的就是全部修改的结果")
                .containsExactlyInAnyOrderElementsOf(expected);
        assertThat(results.stream().filter(result -> result.getDomain().equals("shared.example.com"))
                .map(DomainBindResult::getStatus)).as("同一个域名只有一个请求增加,其余的看到它已经在站点里")
                .containsExactlyInAnyOrder(ADDED, EXISTS, EXISTS, EXISTS, EXISTS, EXISTS, EXISTS, EXISTS);
    }

    // ---------- 移除 ----------

    @Test
    void removesOneDomainRepeatedly() {
        gateway.siteHostService.add(1, List.of("b.example.com"));
        gateway.audit.clear();

        for (int i = 0; i < 2; i++) {
            gateway.siteHostService.remove(1, "A.example.com");
            assertThat(domains(1)).containsExactly("b.example.com");
        }

        assertThat(deliveredDomains(1)).containsExactly("b.example.com");
        assertThat(gateway.audit.notes()).as("第二次没有改动").containsExactly("站点 站点,移除域名 a.example.com");
    }

    @Test
    void siteRemainsWithoutDomains() {
        gateway.siteHostService.remove(1, "a.example.com");

        assertThat(domains(1)).isEmpty();
        assertThat(deliveredDomains(1)).isEmpty();
        assertThat(gateway.proxy.loadedText()).as("没有域名的站点在 Kong 里什么都没有").isEmpty();
        assertThat(gateway.certificateService.list(1)).isEmpty();

        assertThat(statuses(gateway.siteHostService.add(1, List.of("a.example.com")))).containsExactly(ADDED);
        assertThat(deliveredDomains(1)).containsExactly("a.example.com");
    }

    @Test
    void siteMustExistAndDomainMustBeValid() {
        assertRejected(() -> gateway.siteHostService.add(9, List.of("b.example.com")),
                Type.NOT_FOUND, ErrorCode.SITE_NOT_FOUND);
        assertRejected(() -> gateway.siteHostService.remove(9, "a.example.com"),
                Type.NOT_FOUND, ErrorCode.SITE_NOT_FOUND);
        assertRejected(() -> gateway.siteHostService.move(alice, 9, 1, List.of("a.example.com")),
                Type.NOT_FOUND, ErrorCode.SITE_NOT_FOUND);
        // 增加时格式不正确的域名只是一条结果,移除和移动时整个请求被拒绝
        assertRejected(() -> gateway.siteHostService.remove(1, "bad_name"), Type.INVALID, ErrorCode.DOMAIN_INVALID);
        assertRejected(() -> gateway.siteHostService.move(alice, 1, 9, List.of("bad_name")),
                Type.INVALID, ErrorCode.DOMAIN_INVALID);
    }

    // ---------- 移动 ----------

    @Test
    void movesDomainsWithCertificates() {
        gateway.siteService.create(alice, staticSite("新站点", List.of("c.example.com")));
        gateway.siteHostService.add(1, List.of("b.example.com"));
        gateway.certificateIssuer.runOnce();
        assertThat(gateway.authority.issued()).hasSize(3);
        int loads = gateway.proxy.loads();
        gateway.audit.clear();

        SiteResult target = gateway.siteHostService.move(alice, 1, 2, List.of("b.example.com", "A.example.com"));

        assertThat(target.getId()).isEqualTo(2);
        assertThat(target.getDomains()).containsExactly("c.example.com", "b.example.com", "a.example.com");
        assertThat(gateway.proxy.loads()).as("一次生效").isEqualTo(loads + 1);
        assertThat(domains(1)).isEmpty();
        assertThat(deliveredDomains(1)).isEmpty();
        assertThat(deliveredDomains(2)).containsExactly("c.example.com", "b.example.com", "a.example.com");
        assertThat(gateway.configuration().getCertificates()).extracting(IssuedCertificate::getDomain)
                .containsExactly("a.example.com", "b.example.com", "c.example.com");
        assertThat(gateway.audit.notes())
                .containsExactly("从站点 站点 移到站点 新站点,域名 b.example.com、a.example.com");
        gateway.certificateIssuer.runOnce();
        assertThat(gateway.authority.issued()).as("证书一起保留,不用重新签发").hasSize(3);

        gateway.audit.clear();
        assertThat(gateway.siteHostService.move(alice, 1, 2, List.of("a.example.com")).getDomains())
                .as("已经在目标站点里的视为完成").containsExactly("c.example.com", "b.example.com", "a.example.com");
        assertThat(gateway.audit.notes()).isEmpty();
        assertRejected(() -> gateway.siteHostService.move(alice, 2, 2, List.of("a.example.com")),
                Type.INVALID, ErrorCode.VALIDATION_FAILED).withMessage("目标站点与当前站点相同");
    }

    @Test
    void movesAllOrNothing() {
        gateway.siteService.create(alice, staticSite("c.example.com"));
        gateway.siteService.create(bob, staticSite("bob.example.com"));
        int requests = gateway.proxy.requests.get();

        assertRejected(() -> gateway.siteHostService.move(alice, 1, 2,
                        List.of("a.example.com", "bob.example.com", "x.example.com")),
                Type.NOT_FOUND, ErrorCode.DOMAIN_NOT_FOUND)
                .satisfies(e -> assertThat(e.getDetails())
                        .isEqualTo(Map.of("domains", List.of("bob.example.com", "x.example.com"))));

        // 他人的站点与不存在的站点没有区别
        assertRejected(() -> gateway.siteHostService.move(alice, 1, 3, List.of("a.example.com")),
                Type.NOT_FOUND, ErrorCode.SITE_NOT_FOUND).withMessage("站点不存在:3")
                .satisfies(e -> assertThat(e.getDetails()).isEmpty());
        assertRejected(() -> gateway.siteHostService.move(alice, 1, 9, List.of("a.example.com")),
                Type.NOT_FOUND, ErrorCode.SITE_NOT_FOUND).withMessage("站点不存在:9")
                .satisfies(e -> assertThat(e.getDetails()).isEmpty());

        assertThat(domains(1)).containsExactly("a.example.com");
        assertThat(domains(3)).containsExactly("bob.example.com");
        assertThat(gateway.proxy.requests.get()).isEqualTo(requests);

        assertThat(gateway.siteHostService.move(gateway.admin, 1, 3, List.of("a.example.com")).getDomains())
                .as("管理员可以移到任何人的站点").containsExactly("bob.example.com", "a.example.com");
    }

    @Test
    void movingCountsAgainstTheLimitOfTheTarget() {
        GatewayFixture small = new GatewayFixture(settings -> settings.maxDomains(2));
        CurrentUser carol = small.createUser("carol");
        small.siteService.create(carol, staticSite("a.example.com", "b.example.com"));
        small.siteService.create(carol, staticSite("c.example.com"));

        assertRejected(() -> small.siteHostService.move(carol, 1, 2, List.of("a.example.com", "b.example.com")),
                Type.INVALID, ErrorCode.DOMAIN_LIMIT_EXCEEDED)
                .satisfies(e -> assertThat(e.getDetails()).isEqualTo(Map.of("limit", 2, "count", 3)));
        assertThat(small.siteService.get(1).getDomains()).containsExactly("a.example.com", "b.example.com");

        small.siteHostService.move(carol, 1, 2, List.of("a.example.com"));
        assertThat(small.siteHostService.move(carol, 1, 2, List.of("a.example.com")).getDomains())
                .as("已经在目标站点里的不计入").containsExactly("c.example.com", "a.example.com");
    }
}
