package com.fairylandfuture.gateway.infrastructure.persistence.repository;

import com.fairylandfuture.gateway.common.enums.CertificateState;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.CertificateFilter;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.CertificateStatus;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.CertificateSummary;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.SiteCertificateStatus;
import com.fairylandfuture.gateway.domain.model.site.valueobject.DomainName;
import com.fairylandfuture.gateway.infrastructure.InfrastructureTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

/**
 * 总览用到的统计,和跨站点的证书列表。两者都从站点的域名出发,还没有证书记录的域名也算在内。
 * 调用方是管理员还是普通用户、关键字的整理、每页数量的上下限由应用层决定,这里只有查询本身。
 */
class OverviewRepositoryTest extends InfrastructureTest {

    /**
     * 已经签发过的证书。后面接上到期时间与现在的差。
     */
    private static final String ISSUED =
            "directory = 'acme://test', chain = 'C', private_key = '\\x00', expires_at = now() ";

    private long web;

    /**
     * 不带任何条件,一次读完。
     */
    private static CertificateFilter.CertificateFilterBuilder everything() {
        return CertificateFilter.builder().before(Long.MAX_VALUE).limit(500);
    }

    private static CertificateSummary summary(long active, long pending, long failed, long expired,
                                              long renewalFailing, long waitingDns) {
        return new CertificateSummary(active, pending, failed, expired, renewalFailing, waitingDns);
    }

    @BeforeEach
    void createUpstream() {
        web = upstream("a", "a:80");
    }

    @Test
    void emptyGatewayHasZeroCounts() {
        assertThat(sites.count(null)).isZero();
        assertThat(upstreams.count()).isOne();
        assertThat(certificates.summarize(null)).usingRecursiveComparison().isEqualTo(summary(0, 0, 0, 0, 0, 0));
        assertThat(certificates.findStatuses(everything().build())).isEmpty();

        // 站点还在,但没有域名了:统计的是域名,不是站点
        long id = addSite("没有域名", ADMIN, "only.example.com");
        sites.removeDomain(id, DomainName.parse("only.example.com"));
        assertThat(sites.count(null)).isOne();
        assertThat(certificates.summarize(null)).usingRecursiveComparison().isEqualTo(summary(0, 0, 0, 0, 0, 0));
        assertThat(certificates.findStatuses(everything().build())).isEmpty();
    }

    @Test
    void countsAndFiltersByState() {
        addSite("证书状态", ADMIN, "active.example.com", "renewing.example.com", "expired.example.com",
                "silent.example.com", "failed.example.com", "waiting.example.com", "pending.example.com",
                "fresh.example.com");
        setCertificate("active.example.com", ISSUED + "+ interval '30 days'");
        setCertificate("renewing.example.com", ISSUED + "+ interval '5 days', last_error = '续期失败'");
        setCertificate("expired.example.com", ISSUED + "- interval '1 day', last_error = '续期失败'");
        // 关闭证书签发后过期的证书没有失败记录
        setCertificate("silent.example.com", ISSUED + "- interval '1 day'");
        setCertificate("failed.example.com", "last_error = '连接被拒绝', failures = 1");
        setCertificate("waiting.example.com", "last_error = '域名解析到 198.51.100.7', waiting_dns = true");
        // 刚绑定的域名还没有证书的记录
        assertThat(jdbc.sql("delete from certificates where domain = 'fresh.example.com'").update()).isOne();

        CertificateSummary summary = certificates.summarize(null);
        assertThat(summary).usingRecursiveComparison().isEqualTo(summary(2, 3, 1, 2, 1, 1));
        assertThat(summary.getTotal()).as("四种状态相加是域名的数量").isEqualTo(8);

        assertThat(domains(everything())).hasSize(8);
        assertThat(domains(everything().state(CertificateState.ACTIVE)))
                .containsExactlyInAnyOrder("active.example.com", "renewing.example.com");
        assertThat(domains(everything().state(CertificateState.PENDING)))
                .containsExactlyInAnyOrder("waiting.example.com", "pending.example.com", "fresh.example.com");
        assertThat(domains(everything().state(CertificateState.FAILED))).containsExactly("failed.example.com");
        assertThat(domains(everything().state(CertificateState.EXPIRED)))
                .containsExactlyInAnyOrder("expired.example.com", "silent.example.com");
        for (CertificateState state : CertificateState.values()) {
            assertThat(certificates.findStatuses(everything().state(state).build()))
                    .as("筛选用的规则与 CertificateStatus 算出的状态一致").isNotEmpty()
                    .allSatisfy(found -> assertThat(found.getStatus().getState()).isEqualTo(state));
        }

        assertThat(domains(everything().attention(true))).containsExactlyInAnyOrder("renewing.example.com",
                "expired.example.com", "silent.example.com", "failed.example.com", "waiting.example.com");
        assertThat(domains(everything().attention(true).state(CertificateState.PENDING)))
                .containsExactly("waiting.example.com");
        assertThat(domains(everything().attention(false))).hasSize(8);

        assertThat(certificates.findStatuses(everything().keyword("fresh").build())).singleElement()
                .extracting(SiteCertificateStatus::getStatus).satisfies(fresh -> {
                    assertThat(fresh.getDomain()).isEqualTo("fresh.example.com");
                    assertThat(fresh.getState()).isEqualTo(CertificateState.PENDING);
                    assertThat(fresh.getExpiresAt()).isNull();
                    assertThat(fresh.getNextAttemptAt()).isNull();
                    assertThat(fresh.getLastError()).isNull();
                    assertThat(fresh.getLastAttemptAt()).isNull();
                    assertThat(fresh.isWaitingDns()).isFalse();
                });
        assertThat(certificates.findStatuses(everything().keyword("waiting").build())).singleElement()
                .extracting(SiteCertificateStatus::getStatus)
                .extracting(CertificateStatus::getLastError, CertificateStatus::isWaitingDns)
                .containsExactly("域名解析到 198.51.100.7", true);
        assertThat(certificates.findStatuses(everything().keyword("renewing").build())).singleElement()
                .extracting(SiteCertificateStatus::getStatus).satisfies(renewing -> {
                    assertThat(renewing.getState()).isEqualTo(CertificateState.ACTIVE);
                    assertThat(renewing.getLastError()).isEqualTo("续期失败");
                    assertThat(renewing.getExpiresAt()).isNotNull();
                    assertThat(renewing.getNextAttemptAt()).isNotNull();
                });
    }

    @Test
    void listsNewestDomainsFirstWithTheirSite() {
        long alice = user("alice");
        long first = addSite("第一个", ADMIN, "a1.example.com", "a2.example.com");
        long second = addSite("第二个", alice, "b1.example.com");

        List<SiteCertificateStatus> found = certificates.findStatuses(everything().build());

        assertThat(found).extracting(SiteCertificateStatus::getId)
                .hasSize(3).doesNotHaveDuplicates().isSortedAccordingTo(Comparator.reverseOrder());
        assertThat(found).extracting(SiteCertificateStatus::getSiteId, SiteCertificateStatus::getSiteName,
                        SiteCertificateStatus::getOwnerName)
                .containsExactly(tuple(second, "第二个", "alice"), tuple(first, "第一个", "admin"),
                        tuple(first, "第一个", "admin"));
        assertThat(found.getFirst().getStatus())
                .extracting(CertificateStatus::getDomain, CertificateStatus::getState)
                .containsExactly("b1.example.com", CertificateState.PENDING);
        // 翻页用的编号是域名记录的编号,还没有证书记录的域名也有
        for (SiteCertificateStatus status : found) {
            assertThat(status.getId()).isEqualTo(jdbc.sql("select id from site_domains where domain = ?")
                    .param(status.getStatus().getDomain()).query(Long.class).single());
        }
    }

    @Test
    void pagesWithBeforeAndLimit() {
        addSite("分页", ADMIN, "p1.example.com", "p2.example.com", "p3.example.com", "p4.example.com",
                "p5.example.com");
        List<Long> newestFirst = certificates.findStatuses(everything().build()).stream()
                .map(SiteCertificateStatus::getId).toList();

        List<Long> seen = new ArrayList<>();
        List<Integer> sizes = new ArrayList<>();
        long before = Long.MAX_VALUE;
        for (int page = 0; page < 4; page++) {
            List<SiteCertificateStatus> found = certificates.findStatuses(
                    CertificateFilter.builder().before(before).limit(2).build());
            sizes.add(found.size());
            found.forEach(status -> seen.add(status.getId()));
            if (!found.isEmpty()) {
                before = found.getLast().getId();
            }
        }

        assertThat(sizes).containsExactly(2, 2, 1, 0);
        assertThat(seen).as("每条只出现一次,顺序与一次读完相同").hasSize(5).isEqualTo(newestFirst);
        assertThat(certificates.findStatuses(CertificateFilter.builder().before(Long.MAX_VALUE).limit(1).build()))
                .extracting(SiteCertificateStatus::getId).containsExactly(newestFirst.getFirst());
        assertThat(domains(everything().before(newestFirst.getLast()))).as("不包含 before 自己").isEmpty();
        assertThat(domains(everything().before(0))).isEmpty();
    }

    /**
     * 关键字由应用层去掉首尾空格并转成小写,没有内容时传 null。
     * 不转义的话,_ 会匹配 a-b 里的连字符,% 会匹配全部,结尾的反斜杠会让查询出错。
     */
    @Test
    void searchesDomainsLiterally() {
        addSite("搜索", ADMIN, "shop.example.com", "a-b.example.com", "other.example.net");

        assertThat(domains(everything().keyword("shop"))).containsExactly("shop.example.com");
        assertThat(domains(everything().keyword("shop.example"))).containsExactly("shop.example.com");
        assertThat(domains(everything().keyword("example"))).hasSize(3);
        assertThat(domains(everything().keyword("example.net").state(CertificateState.PENDING)))
                .containsExactly("other.example.net");
        assertThat(domains(everything().keyword("example.net").state(CertificateState.ACTIVE))).isEmpty();
        assertThat(domains(everything().keyword(null))).as("没有关键字时不限制").hasSize(3);
        assertThat(domains(everything().keyword("a-b"))).containsExactly("a-b.example.com");
        assertThat(domains(everything().keyword("a_b"))).isEmpty();
        assertThat(domains(everything().keyword("%"))).isEmpty();
        assertThat(domains(everything().keyword("\\"))).isEmpty();
        assertThat(domains(everything().keyword("missing"))).isEmpty();
        assertThat(domains(everything().keyword("搜索"))).as("只按域名,不按站点名称").isEmpty();
    }

    /**
     * 管理域名的证书不属于任何站点,在系统状态里另外查看。
     */
    @Test
    void doesNotIncludeTheAdminDomainCertificate() {
        addSite("站点", ADMIN, "www.example.com");
        certificates.createMissing("gw.example.com");
        setCertificate("gw.example.com", "last_error = '签发失败', failures = 1");
        assertThat(count("certificates")).isEqualTo(2);

        CertificateSummary summary = certificates.summarize(null);
        assertThat(summary).usingRecursiveComparison().isEqualTo(summary(0, 1, 0, 0, 0, 0));
        assertThat(summary.getTotal()).isOne();
        assertThat(domains(everything())).containsExactly("www.example.com");
        assertThat(domains(everything().attention(true))).isEmpty();
        assertThat(domains(everything().state(CertificateState.FAILED))).isEmpty();
        assertThat(domains(everything().keyword("gw"))).isEmpty();
    }

    /**
     * 每个用户的证书状态都与别人的不同,任何一张算到别人头上都会被发现。后端所有人都能查看,数量不区分所有者。
     */
    @Test
    void countsOnlySitesOfTheOwner() {
        long alice = user("alice");
        long bob = user("bob");
        long carol = user("carol");
        addSite("alice 的", alice, "alice.example.com");
        addSite("bob 的", bob, "bob.example.com", "www.bob.example.com");
        addSite("管理员的", ADMIN, "admin.example.com");
        setCertificate("bob.example.com", "last_error = '连接被拒绝', failures = 1");
        setCertificate("www.bob.example.com", ISSUED + "+ interval '5 days', last_error = '续期失败'");
        setCertificate("admin.example.com", ISSUED + "- interval '1 day'");

        assertThat(sites.count(alice)).isOne();
        assertThat(sites.count(bob)).isOne();
        assertThat(sites.count(carol)).as("没有站点的用户").isZero();
        assertThat(sites.count(null)).isEqualTo(3);
        assertThat(upstreams.count()).isOne();

        assertThat(certificates.summarize(alice)).usingRecursiveComparison().isEqualTo(summary(0, 1, 0, 0, 0, 0));
        assertThat(certificates.summarize(bob)).usingRecursiveComparison().isEqualTo(summary(1, 0, 1, 0, 1, 0));
        assertThat(certificates.summarize(carol)).usingRecursiveComparison().isEqualTo(summary(0, 0, 0, 0, 0, 0));
        assertThat(certificates.summarize(ADMIN)).as("管理员名下的,不是全部")
                .usingRecursiveComparison().isEqualTo(summary(0, 0, 0, 1, 0, 0));
        assertThat(certificates.summarize(null)).usingRecursiveComparison().isEqualTo(summary(1, 1, 1, 1, 1, 0));
    }

    /**
     * 三个域名都同时符合下面每一种筛选,少了所有者这个条件就会带出别人的。
     */
    @Test
    void listsOnlyCertificatesOfTheOwner() {
        long alice = user("alice");
        long bob = user("bob");
        addSite("alice 的", alice, "alice.example.com");
        addSite("bob 的", bob, "bob.example.com");
        addSite("管理员的", ADMIN, "admin.example.com");
        assertThat(jdbc.sql("update certificates set last_error = '还没有解析', waiting_dns = true").update())
                .isEqualTo(3);

        List<CertificateFilter.CertificateFilterBuilder> filters = List.of(everything(),
                everything().keyword("example"), everything().state(CertificateState.PENDING),
                everything().attention(true), everything().attention(false).limit(500));
        for (CertificateFilter.CertificateFilterBuilder filter : filters) {
            assertThat(domains(filter.ownerId(alice))).containsExactly("alice.example.com");
            assertThat(domains(filter.ownerId(null))).as("不限制所有者")
                    .containsExactly("admin.example.com", "bob.example.com", "alice.example.com");
        }
        assertThat(domains(everything().ownerId(alice).keyword("bob"))).isEmpty();
        assertThat(certificates.findStatuses(everything().ownerId(alice).build()))
                .extracting(SiteCertificateStatus::getOwnerName).containsExactly("alice");
        assertThat(certificates.findStatuses(everything().build()))
                .extracting(SiteCertificateStatus::getOwnerName).containsExactly("admin", "bob", "alice");
    }

    /**
     * 证书的记录平时由后台任务建立,这里直接建立,再用 {@link #setCertificate} 改成需要的状态。
     */
    private long addSite(String name, long ownerId, String... domains) {
        long id = site(name, ownerId, List.of(domains), proxy("/", web));
        certificates.createMissing(null);
        return id;
    }

    private void setCertificate(String domain, String assignments) {
        assertThat(jdbc.sql("update certificates set " + assignments + " where domain = ?").param(domain).update())
                .as(domain).isOne();
    }

    private List<String> domains(CertificateFilter.CertificateFilterBuilder filter) {
        return certificates.findStatuses(filter.build()).stream()
                .map(status -> status.getStatus().getDomain()).toList();
    }
}
