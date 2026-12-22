package com.fairylandfuture.gateway.application.service;

import com.fairylandfuture.gateway.application.contract.command.SiteCommand;
import com.fairylandfuture.gateway.application.contract.command.SiteCommand.RuleCommand;
import com.fairylandfuture.gateway.application.contract.result.site.SiteResult;
import com.fairylandfuture.gateway.application.contract.result.site.SiteResult.RuleResult;
import com.fairylandfuture.gateway.application.testkit.Commands;
import com.fairylandfuture.gateway.application.testkit.GatewayFixture;
import com.fairylandfuture.gateway.application.testkit.Rows.SiteRuleRow;
import com.fairylandfuture.gateway.common.enums.ErrorCode;
import com.fairylandfuture.gateway.common.enums.SiteRuleType;
import com.fairylandfuture.gateway.common.exception.DomainException.Type;
import com.fairylandfuture.gateway.domain.model.site.valueobject.SiteRule;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static com.fairylandfuture.gateway.application.testkit.Commands.rateLimit;
import static com.fairylandfuture.gateway.application.testkit.Commands.site;
import static com.fairylandfuture.gateway.application.testkit.Commands.staticFiles;
import static com.fairylandfuture.gateway.application.testkit.DomainAssertions.assertRejected;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 规则的编号:修改站点时保留,下发给 Kong 的规则带着同一个编号。
 */
class SiteRuleTest {

    private final GatewayFixture gateway = new GatewayFixture();

    private static SiteCommand siteWith(RuleCommand.RuleCommandBuilder... rules) {
        return site("a.example.com", rules).name("站点").build();
    }

    private static RuleCommand.RuleCommandBuilder proxy(String path) {
        return Commands.proxy(path, "web");
    }

    private static RuleCommand.RuleCommandBuilder proxy(long ruleId, String path) {
        return proxy(path).ruleId(ruleId);
    }

    /**
     * 用例返回的规则,按顺序,每条为“编号 路径”。
     */
    private static List<String> rules(SiteResult result) {
        return result.getRules().stream().map(rule -> rule.getRuleId() + " " + rule.getPath()).toList();
    }

    /**
     * 每条为“编号 路径 stripPrefix”。
     */
    private static List<String> stripPrefixes(SiteResult result) {
        return result.getRules().stream()
                .map(rule -> rule.getRuleId() + " " + rule.getPath() + " " + rule.getStripPrefix()).toList();
    }

    @BeforeEach
    void createBackend() {
        gateway.createUpstream("web", "web:80");
    }

    private SiteResult update(long siteId, RuleCommand.RuleCommandBuilder... rules) {
        return gateway.siteService.update(gateway.admin, siteId, siteWith(rules));
    }

    /**
     * 站点保存的规则,按顺序,每条为“编号 路径”。
     */
    private List<String> rules(long siteId) {
        return gateway.database.rulesOf(siteId).stream().map(rule -> rule.id + " " + rule.path).toList();
    }

    /**
     * Kong 当前的配置里站点的规则,按顺序,每条为“编号 路径”。
     */
    private List<String> deliveredRules(long siteId) {
        return gateway.configuredSite(siteId).getRules().stream().map(rule -> rule.getId() + " " + rule.getPath())
                .toList();
    }

    @Test
    void createAssignsRuleIds() {
        SiteResult created = gateway.createSite(siteWith(proxy("/a"), proxy("/b")));

        assertThat(rules(created)).containsExactly("1 /a", "2 /b");
        assertThat(rules(gateway.siteService.get(1))).containsExactly("1 /a", "2 /b");
        assertThat(deliveredRules(1)).as("Kong 的服务按这些编号命名").containsExactly("1 /a", "2 /b");
    }

    @Test
    void createDoesNotAcceptRuleIds() {
        int loads = gateway.proxy.loads();

        assertRejected(() -> gateway.createSite(siteWith(proxy(1, "/a"))), Type.INVALID, ErrorCode.VALIDATION_FAILED)
                .withMessageContaining("新建站点时不能指定 ruleId");

        assertThat(gateway.database.sites.size()).isZero();
        assertThat(gateway.proxy.loads()).isEqualTo(loads);
    }

    @Test
    void updateKeepsRuleIds() {
        gateway.createSite(siteWith(proxy("/a"), proxy("/b"), proxy("/c")));

        gateway.siteService.update(gateway.admin, 1,
                site("a.example.com", proxy("/a"), proxy("/b"), proxy("/c")).name("改名").build());
        assertThat(rules(1)).as("只改名称").containsExactly("1 /a", "2 /b", "3 /c");

        assertThat(rules(update(1, proxy("/c"), proxy("/a"), proxy("/b")))).containsExactly("3 /c", "1 /a", "2 /b");
        assertThat(rules(1)).as("调整顺序").containsExactly("3 /c", "1 /a", "2 /b");
        assertThat(deliveredRules(1)).containsExactly("3 /c", "1 /a", "2 /b");

        update(1, proxy(2, "/b2"), proxy("/c"));
        assertThat(rules(1)).as("带编号改路径,删除没有提交的规则").containsExactly("2 /b2", "3 /c");
        assertThat(deliveredRules(1)).containsExactly("2 /b2", "3 /c");

        update(1, proxy(3, "/b2"), proxy(2, "/c"));
        assertThat(rules(1)).as("交换两条规则的路径").containsExactly("3 /b2", "2 /c");
        assertThat(deliveredRules(1)).containsExactly("3 /b2", "2 /c");

        update(1, proxy("/c"), proxy("/new"));
        assertThat(rules(1)).as("新规则得到新编号").containsExactly("2 /c", "4 /new");
        assertThat(deliveredRules(1)).containsExactly("2 /c", "4 /new");
    }

    /**
     * 原有规则 1 的路径是 /a。先列出没有编号的 /a,再把规则 1 改到 /b:规则 1 已经按编号对应到 /b,所以 /a 是新的规则。
     * 交换提交的顺序,结果相同。
     */
    @Test
    void matchingDoesNotDependOnOrder() {
        gateway.createSite(siteWith(proxy("/a")));
        update(1, proxy("/a"), proxy(1, "/b"));
        assertThat(rules(1)).containsExactly("2 /a", "1 /b");

        gateway.createSite(site("b.example.com", proxy("/a")).name("站点").build());
        gateway.siteService.update(gateway.admin, 2,
                site("b.example.com", proxy(3, "/b"), proxy("/a")).name("站点").build());
        assertThat(rules(2)).containsExactly("3 /b", "4 /a");
    }

    @Test
    void rejectsInvalidRuleIds() {
        gateway.createSite(siteWith(proxy("/a"), proxy("/b")));
        gateway.createSite(site("b.example.com", proxy("/c")).name("其他").build());
        int loads = gateway.proxy.loads();

        assertRejected(() -> update(1, proxy(1, "/a"), proxy(1, "/b")), Type.INVALID, ErrorCode.VALIDATION_FAILED)
                .withMessage("ruleId 重复:1")
                .satisfies(e -> assertThat(e.getDetails()).isEqualTo(Map.of("ruleId", 1L)));
        assertRejected(() -> update(1, proxy(3, "/c")), Type.INVALID, ErrorCode.VALIDATION_FAILED)
                .as("其他站点的规则")
                .satisfies(e -> assertThat(e.getDetails()).isEqualTo(Map.of("ruleId", 3L)));
        assertRejected(() -> update(1, proxy(9, "/a")), Type.INVALID, ErrorCode.VALIDATION_FAILED)
                .as("编号无效时不改为按路径对应")
                .satisfies(e -> assertThat(e.getDetails()).isEqualTo(Map.of("ruleId", 9L)));

        assertThat(rules(1)).containsExactly("1 /a", "2 /b");
        assertThat(rules(2)).containsExactly("3 /c");
        assertThat(gateway.proxy.loads()).isEqualTo(loads);
    }

    @Test
    void staticRulesKeepStripPrefix() {
        gateway.createSite(siteWith(staticFiles("/docs/").stripPrefix(false), staticFiles("/old").stripPrefix(false)));

        SiteResult updated = update(1, staticFiles("/manual/").ruleId(1L), staticFiles("/old/"), staticFiles("/new/"));
        assertThat(stripPrefixes(updated)).as("原有的规则不变,只差末尾 / 的沿用,新规则去掉前缀")
                .containsExactly("1 /manual/ false", "3 /old/ false", "4 /new/ true");

        update(1, proxy(1, "/manual/"), staticFiles("/old/"));
        SiteResult restored = update(1, staticFiles("/manual/").ruleId(1L), staticFiles("/old/"));
        assertThat(stripPrefixes(restored)).as("PROXY 改回 STATIC 时按新的规则处理")
                .containsExactly("1 /manual/ true", "3 /old/ false");
    }

    /**
     * 修改原有的规则时,没有提交的可选设置要清除,不能保留旧值。
     */
    @Test
    void updateClearsOptionalSettings() {
        gateway.createSite(siteWith(proxy("/a").websocket(true).requireKey(true).readTimeout(360)
                .rateLimit(rateLimit(5, 60, 600))));
        assertThat(gateway.database.pluginConfigs.size()).isEqualTo(2);

        RuleResult plain = update(1, proxy("/a")).getRules().getFirst();
        assertThat(plain.getWebsocket()).isFalse();
        assertThat(plain.getReadTimeout()).isNull();
        assertThat(gateway.configuredSite(1).getRules().getFirst()).satisfies(delivered -> {
            assertThat(delivered.isWebsocket()).isFalse();
            assertThat(delivered.getReadTimeout()).isNull();
        });
        assertThat(gateway.database.pluginConfigs.size()).as("访问密钥和限流的覆盖一起删除").isZero();

        update(1, proxy("/a").readTimeout(60).rateLimit(rateLimit(1, null, null)));
        RuleResult converted = update(1, staticFiles("/a").ruleId(1L)).getRules().getFirst();
        assertThat(converted.getType()).isEqualTo(SiteRuleType.STATIC);
        assertThat(converted.getUpstream()).isNull();
        assertThat(converted.getReadTimeout()).isNull();
        assertThat(converted.getStripPrefix()).isTrue();
        SiteRule delivered = gateway.configuredSite(1).getRules().getFirst();
        assertThat(delivered.getType()).isEqualTo(SiteRuleType.STATIC);
        assertThat(delivered.getUpstreamId()).isNull();
        assertThat(delivered.getReadTimeout()).isNull();
        assertThat(gateway.database.pluginConfigs.size()).isZero();
    }

    /**
     * 违反提交时才检查的约束时,在下发前失败,不能等 Kong 加载了配置才在提交时失败。
     */
    @Test
    void deferredConstraintsAreCheckedBeforePublishing() {
        gateway.createSite(siteWith(proxy("/a")));
        int loads = gateway.proxy.loads();
        AtomicBoolean inserted = new AtomicBoolean();

        assertThatThrownBy(() -> gateway.publisher.change(() -> {
            SiteRuleRow sameOrder = new SiteRuleRow();
            sameOrder.siteId = 1;
            sameOrder.position = 0;
            sameOrder.path = "/b";
            sameOrder.type = SiteRuleType.STATIC;
            gateway.database.siteRules.insert(sameOrder);
            inserted.set(true);
            return null;
        })).isInstanceOf(DataIntegrityViolationException.class);

        assertThat(inserted).as("插入时没有检查").isTrue();
        assertThat(gateway.proxy.loads()).isEqualTo(loads);
        assertThat(rules(1)).containsExactly("1 /a");
    }
}
