package com.fairylandfuture.gateway.application.service;

import com.fairylandfuture.gateway.application.contract.command.CertificateQuery;
import com.fairylandfuture.gateway.application.contract.result.certificate.SiteCertificateResult;
import com.fairylandfuture.gateway.application.contract.result.overview.OverviewResult;
import com.fairylandfuture.gateway.application.contract.result.overview.OverviewResult.CertificateCounts;
import com.fairylandfuture.gateway.application.contract.shared.CurrentUser;
import com.fairylandfuture.gateway.application.testkit.GatewayFixture;
import com.fairylandfuture.gateway.application.testkit.Rows.CertificateRow;
import com.fairylandfuture.gateway.common.enums.CertificateState;
import com.fairylandfuture.gateway.common.enums.ErrorCode;
import com.fairylandfuture.gateway.common.enums.UserRole;
import com.fairylandfuture.gateway.common.exception.DomainException.Type;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static com.fairylandfuture.gateway.application.testkit.Commands.proxy;
import static com.fairylandfuture.gateway.application.testkit.Commands.site;
import static com.fairylandfuture.gateway.application.testkit.DomainAssertions.assertRejected;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * 总览和跨站点的证书列表里由应用层决定的部分:按调用方取谁的数据、查询条件的整理和校验、一页返回多少。
 * 证书算哪种状态、怎样筛选和排序由查询语句决定,在 gateway-infrastructure 测试。
 */
class OverviewTest {

    private final GatewayFixture gateway = new GatewayFixture();

    /**
     * prefix-1.example.com 到 prefix-count.example.com。
     */
    private static List<String> domains(String prefix, int count) {
        return IntStream.rangeClosed(1, count).mapToObj(i -> prefix + "-" + i + ".example.com").toList();
    }

    @SafeVarargs
    private static List<String> concat(List<String>... lists) {
        return Stream.of(lists).flatMap(List::stream).toList();
    }

    @BeforeEach
    void createUpstream() {
        gateway.createUpstream("a", "a:80");
    }

    private void addSite(CurrentUser owner, String name, List<String> domains) {
        gateway.siteService.create(owner,
                site(domains.getFirst(), proxy("/", "a")).name(name).domains(domains).build());
    }

    /**
     * 证书的记录平时由后台任务建立,这里直接建立,再改成需要的状态。
     */
    private void certificates(List<String> domains, Consumer<CertificateRow> state) {
        gateway.certificates.createMissing(null);
        domains.forEach(domain -> state.accept(gateway.database.certificate(domain)));
    }

    private static Consumer<CertificateRow> issued(Duration untilExpiry, String lastError) {
        return row -> {
            row.directory = "acme://test";
            row.chain = "C";
            row.privateKey = "K";
            row.expiresAt = Instant.now().plus(untilExpiry);
            row.lastError = lastError;
        };
    }

    private OverviewResult overview(CurrentUser caller) {
        return gateway.overviewService.overview(caller);
    }

    /**
     * 没有指定的条件与接口层的默认值相同:不限状态和关键字,从最新的开始,一页 100 条。
     */
    private List<SiteCertificateResult> search(CurrentUser caller,
                                               UnaryOperator<CertificateQuery.CertificateQueryBuilder> conditions) {
        return gateway.certificateService.search(caller,
                conditions.apply(CertificateQuery.builder().before(Long.MAX_VALUE).limit(100)).build());
    }

    private List<String> found(CurrentUser caller,
                               UnaryOperator<CertificateQuery.CertificateQueryBuilder> conditions) {
        return search(caller, conditions).stream().map(SiteCertificateResult::getDomain).toList();
    }

    @Test
    void emptyGatewayHasZeroCounts() {
        OverviewResult empty = overview(gateway.admin);

        assertThat(empty.getSites()).isZero();
        assertThat(empty.getDomains()).isZero();
        assertThat(empty.getUpstreams()).isEqualTo(1);
        assertThat(empty.getCertificates()).usingRecursiveComparison()
                .isEqualTo(new CertificateCounts(0, 0, 0, 0, 0, 0));
        assertThat(search(gateway.admin, all -> all)).isEmpty();

        addSite(gateway.admin, "没有域名", List.of("only.example.com"));
        gateway.siteHostService.remove(1, "only.example.com");

        OverviewResult withoutDomains = overview(gateway.admin);
        assertThat(withoutDomains.getSites()).isEqualTo(1);
        assertThat(withoutDomains.getDomains()).isZero();
        assertThat(withoutDomains.getCertificates()).usingRecursiveComparison()
                .isEqualTo(new CertificateCounts(0, 0, 0, 0, 0, 0));
    }

    /**
     * 每一项的数量都不同,放错位置时能看出来。
     */
    @Test
    void reportsEachCountUnderItsOwnName() {
        gateway.createUpstream("b", "b:80");
        List<String> healthy = domains("healthy", 3);
        List<String> renewing = domains("renewing", 2);
        List<String> fresh = domains("fresh", 3);
        List<String> waiting = domains("waiting", 1);
        List<String> failed = domains("failed", 3);
        List<String> expired = domains("expired", 6);
        addSite(gateway.admin, "证书状态", concat(healthy, renewing, fresh, waiting, failed, expired));
        certificates(healthy, issued(Duration.ofDays(30), null));
        certificates(renewing, issued(Duration.ofDays(5), "续期失败"));
        certificates(waiting, row -> {
            row.lastError = "域名解析到 198.51.100.7";
            row.waitingDns = true;
        });
        certificates(failed, row -> row.lastError = "连接被拒绝");
        certificates(expired, issued(Duration.ofDays(-1), null));
        int loads = gateway.proxy.loads();
        int transactions = gateway.transaction.begun();

        OverviewResult overview = overview(gateway.admin);

        assertThat(overview.getSites()).isEqualTo(1);
        assertThat(overview.getUpstreams()).isEqualTo(2);
        assertThat(overview.getDomains()).as("每个域名一张证书,四种状态相加").isEqualTo(18);
        CertificateCounts counts = overview.getCertificates();
        assertThat(counts.getActive()).isEqualTo(5);
        assertThat(counts.getRenewalFailing()).isEqualTo(2);
        assertThat(counts.getPending()).isEqualTo(4);
        assertThat(counts.getWaitingDns()).isEqualTo(1);
        assertThat(counts.getFailed()).isEqualTo(3);
        assertThat(counts.getExpired()).isEqualTo(6);
        assertThat(gateway.proxy.loads()).as("只查询,不下发配置").isEqualTo(loads);
        assertThat(gateway.transaction.begun()).as("不经过 ConfigPublisher,不排队").isEqualTo(transactions);
    }

    @Test
    void passesStateAndAttentionToTheQuery() {
        addSite(gateway.admin, "证书状态", List.of("active.example.com", "renewing.example.com",
                "failed.example.com", "waiting.example.com", "pending.example.com"));
        certificates(List.of("active.example.com"), issued(Duration.ofDays(30), null));
        certificates(List.of("renewing.example.com"), issued(Duration.ofDays(5), "续期失败"));
        certificates(List.of("failed.example.com"), row -> row.lastError = "连接被拒绝");
        certificates(List.of("waiting.example.com"), row -> {
            row.lastError = "域名解析到 198.51.100.7";
            row.waitingDns = true;
        });

        assertThat(found(gateway.admin, all -> all)).hasSize(5);
        assertThat(found(gateway.admin, query -> query.state(CertificateState.ACTIVE)))
                .containsExactlyInAnyOrder("active.example.com", "renewing.example.com");
        assertThat(found(gateway.admin, query -> query.state(CertificateState.FAILED)))
                .containsExactly("failed.example.com");
        assertThat(found(gateway.admin, query -> query.attention(true)))
                .containsExactlyInAnyOrder("renewing.example.com", "failed.example.com", "waiting.example.com");
        assertThat(found(gateway.admin, query -> query.attention(true).state(CertificateState.PENDING)))
                .as("两个条件同时生效").containsExactly("waiting.example.com");
        assertThat(found(gateway.admin, query -> query.attention(false))).hasSize(5);
    }

    @Test
    void listsCertificatesWithTheirSite() {
        CurrentUser alice = gateway.createUser("alice");
        addSite(gateway.admin, "第一个", List.of("a1.example.com", "a2.example.com"));
        addSite(alice, "第二个", List.of("b1.example.com"));
        Instant expiresAt = Instant.now().plus(Duration.ofDays(5));
        certificates(List.of("b1.example.com"), row -> {
            issued(Duration.ofDays(5), "续期失败").accept(row);
            row.expiresAt = expiresAt;
            row.nextAttemptAt = expiresAt.minus(Duration.ofDays(1));
        });

        List<SiteCertificateResult> listed = search(gateway.admin, all -> all);

        assertThat(listed).extracting(SiteCertificateResult::getDomain)
                .containsExactly("b1.example.com", "a2.example.com", "a1.example.com");
        assertThat(listed).extracting(SiteCertificateResult::getSiteId).containsExactly(2L, 1L, 1L);
        assertThat(listed).extracting(SiteCertificateResult::getId).as("翻页用的编号").doesNotHaveDuplicates();
        assertThat(listed.getFirst()).satisfies(first -> {
            assertThat(first.getSiteName()).isEqualTo("第二个");
            assertThat(first.getOwner()).isEqualTo("alice");
            assertThat(first.getState()).isEqualTo(CertificateState.ACTIVE);
            assertThat(first.getExpiresAt()).isEqualTo(expiresAt);
            assertThat(first.getNextAttemptAt()).isEqualTo(expiresAt.minus(Duration.ofDays(1)));
            assertThat(first.getLastError()).isEqualTo("续期失败");
        });
        assertThat(listed.getLast()).satisfies(last -> {
            assertThat(last.getSiteName()).isEqualTo("第一个");
            assertThat(last.getOwner()).isEqualTo("admin");
            assertThat(last.getState()).isEqualTo(CertificateState.PENDING);
            assertThat(last.getExpiresAt()).isNull();
            assertThat(last.getLastError()).isNull();
        });
    }

    @Test
    void pagesWithBeforeAndLimit() {
        addSite(gateway.admin, "分页", domains("p", 5));
        List<String> seen = new ArrayList<>();
        List<Integer> sizes = new ArrayList<>();
        long before = Long.MAX_VALUE;
        for (int page = 0; page < 4; page++) {
            long from = before;
            List<SiteCertificateResult> results = search(gateway.admin, query -> query.before(from).limit(2));
            sizes.add(results.size());
            results.forEach(result -> seen.add(result.getDomain()));
            if (!results.isEmpty()) {
                before = results.getLast().getId();
            }
        }

        assertThat(sizes).containsExactly(2, 2, 1, 0);
        assertThat(seen).containsExactlyInAnyOrderElementsOf(domains("p", 5));
        assertThat(found(gateway.admin, query -> query.before(0))).isEmpty();
    }

    @Test
    void limitsThePageSize() {
        addSite(gateway.admin, "很多域名", domains("many", 501));

        assertThat(found(gateway.admin, query -> query.limit(100_000))).as("一页最多 500 条").hasSize(500);
        assertThat(found(gateway.admin, query -> query.limit(500))).hasSize(500);
        assertThat(found(gateway.admin, query -> query.limit(3))).hasSize(3);
        assertThat(found(gateway.admin, query -> query.limit(0))).as("至少返回一条").hasSize(1);
        assertThat(found(gateway.admin, query -> query.limit(-1))).hasSize(1);
    }

    @Test
    void ignoresCaseAndSurroundingSpacesOfTheKeyword() {
        addSite(gateway.admin, "搜索", List.of("shop.example.com", "a-b.example.com", "other.example.net"));

        assertThat(found(gateway.admin, query -> query.keyword("shop"))).containsExactly("shop.example.com");
        assertThat(found(gateway.admin, query -> query.keyword("  SHOP.Example ")))
                .containsExactly("shop.example.com");
        assertThat(found(gateway.admin, query -> query.keyword("example.net").state(CertificateState.PENDING)))
                .containsExactly("other.example.net");
        assertThat(found(gateway.admin, query -> query.keyword("example.net").state(CertificateState.ACTIVE)))
                .isEmpty();
        assertThat(found(gateway.admin, query -> query.keyword("missing"))).isEmpty();
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "   ", "\t"})
    void emptyKeywordMeansNoFilter(String keyword) {
        addSite(gateway.admin, "搜索", List.of("shop.example.com", "a-b.example.com", "other.example.net"));

        assertThat(found(gateway.admin, query -> query.keyword(keyword))).hasSize(3);
    }

    @Test
    void rejectsKeywordLongerThanADomain() {
        addSite(gateway.admin, "搜索", List.of("shop.example.com"));

        assertRejected(() -> search(gateway.admin, query -> query.keyword("a".repeat(254))), Type.INVALID,
                ErrorCode.VALIDATION_FAILED).withMessage("搜索的内容最长 253 个字符");
        assertThat(found(gateway.admin, query -> query.keyword("a".repeat(253)))).isEmpty();
    }

    /**
     * 总览和跨站点的证书列表不带站点编号,接口层拦不住,由应用层按所有者过滤。
     */
    @Test
    void usersOnlySeeTheirOwnCertificatesAndCounts() {
        CurrentUser alice = gateway.createUser("alice");
        CurrentUser bob = gateway.createUser("bob");
        addSite(alice, "测试站点", List.of("alice.example.com"));
        addSite(bob, "测试站点", List.of("bob.example.com"));
        addSite(gateway.admin, "测试站点", List.of("admin.example.com"));

        OverviewResult own = overview(alice);
        assertThat(own.getSites()).isEqualTo(1);
        assertThat(own.getDomains()).isEqualTo(1);
        assertThat(own.getUpstreams()).as("后端所有人都能查看,数量不区分所有者").isEqualTo(1);
        assertThat(own.getCertificates().getPending()).isEqualTo(1);
        OverviewResult everything = overview(gateway.admin);
        assertThat(everything.getSites()).isEqualTo(3);
        assertThat(everything.getDomains()).isEqualTo(3);
        assertThat(everything.getUpstreams()).isEqualTo(1);
        assertThat(everything.getCertificates().getPending()).isEqualTo(3);

        List<UnaryOperator<CertificateQuery.CertificateQueryBuilder>> queries = List.of(all -> all,
                query -> query.keyword("example"), query -> query.keyword("bob"),
                query -> query.state(CertificateState.PENDING), query -> query.attention(false).limit(500));
        for (int i = 0; i < queries.size(); i++) {
            assertThat(search(alice, queries.get(i))).as("第 %d 个查询", i + 1)
                    .allSatisfy(certificate -> {
                        assertThat(certificate.getDomain()).isEqualTo("alice.example.com");
                        assertThat(certificate.getOwner()).isEqualTo("alice");
                    });
        }
        assertThat(found(alice, all -> all)).containsExactly("alice.example.com");
        assertThat(found(alice, query -> query.keyword("bob"))).isEmpty();
        assertThat(search(gateway.admin, all -> all))
                .extracting(certificate -> certificate.getDomain() + " " + certificate.getOwner())
                .containsExactlyInAnyOrder("alice.example.com alice", "bob.example.com bob",
                        "admin.example.com admin");
        assertThat(found(bob, all -> all)).containsExactly("bob.example.com");
    }

    /**
     * 做了管理员的用户看到全部,不只是自己名下的。
     */
    @Test
    void adminsSeeEverythingWhoeverOwnsIt() {
        CurrentUser alice = gateway.createUser("alice");
        addSite(alice, "测试站点", List.of("alice.example.com"));
        addSite(gateway.admin, "测试站点", List.of("admin.example.com"));
        CurrentUser promoted = new CurrentUser(alice.getUserId(), "alice", UserRole.ADMIN, null);

        assertThat(overview(promoted).getSites()).isEqualTo(2);
        assertThat(found(promoted, all -> all)).containsExactly("admin.example.com", "alice.example.com");
    }
}
