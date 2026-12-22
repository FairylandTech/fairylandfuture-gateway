package com.fairylandfuture.gateway.application.service;

import com.fairylandfuture.gateway.application.contract.command.PluginCommand;
import com.fairylandfuture.gateway.application.contract.command.SiteCommand.RuleCommand;
import com.fairylandfuture.gateway.application.contract.result.plugin.PluginPreviewResult;
import com.fairylandfuture.gateway.application.contract.result.plugin.PluginPreviewResult.PluginChange;
import com.fairylandfuture.gateway.application.contract.result.plugin.PluginPreviewResult.RuleChange;
import com.fairylandfuture.gateway.application.contract.shared.CurrentUser;
import com.fairylandfuture.gateway.application.contract.shared.PluginLocation;
import com.fairylandfuture.gateway.application.testkit.GatewayFixture;
import com.fairylandfuture.gateway.common.enums.ChangeImpact;
import com.fairylandfuture.gateway.common.enums.ErrorCode;
import com.fairylandfuture.gateway.common.enums.PluginMode;
import com.fairylandfuture.gateway.common.enums.PluginSource;
import com.fairylandfuture.gateway.common.enums.RateLimitBy;
import com.fairylandfuture.gateway.common.exception.DomainException.Type;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.RulePlugins;
import com.fairylandfuture.gateway.domain.model.proxy.valueobject.ProxyConfiguration;
import com.fairylandfuture.gateway.domain.model.site.valueobject.SiteRule;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static com.fairylandfuture.gateway.application.testkit.Commands.disabled;
import static com.fairylandfuture.gateway.application.testkit.Commands.enforced;
import static com.fairylandfuture.gateway.application.testkit.Commands.inherit;
import static com.fairylandfuture.gateway.application.testkit.Commands.override;
import static com.fairylandfuture.gateway.application.testkit.Commands.proxy;
import static com.fairylandfuture.gateway.application.testkit.Commands.site;
import static com.fairylandfuture.gateway.application.testkit.Commands.staticFiles;
import static com.fairylandfuture.gateway.application.testkit.DomainAssertions.assertRejected;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

/**
 * 插件变更的预览:统计哪些规则的生效结果会变、是放宽还是收紧。预览不保存、不下发、不加锁。
 */
class PluginPreviewTest {

    private static final PluginLocation GLOBAL = PluginLocation.global();
    private static final PluginLocation SITE = PluginLocation.site(1);

    private final GatewayFixture gateway = new GatewayFixture();

    private CurrentUser alice;

    private static PluginLocation rule(long ruleId) {
        return PluginLocation.rule(1, ruleId);
    }

    private static PluginCommand rateLimit(int second) {
        return override(Map.of("second", second));
    }

    private static PluginCommand deny(String... addresses) {
        return override(Map.of("deny", List.of(addresses)));
    }

    private static List<ChangeImpact> impacts(RuleChange change) {
        return change.getPlugins().stream().map(PluginChange::getImpact).toList();
    }

    /**
     * 一份配置里一条规则最终生效的插件。
     */
    private static RulePlugins pluginsOf(ProxyConfiguration configuration, long ruleId) {
        SiteRule found = configuration.getSites().stream().flatMap(site -> site.getRules().stream())
                .filter(candidate -> candidate.getId() == ruleId).findFirst().orElseThrow();
        return configuration.pluginsOf(found);
    }

    /**
     * 站点 1 属于 alice:规则 1 和 2 是 PROXY,规则 3 是 STATIC。
     */
    @BeforeEach
    void createSite() {
        gateway.createUpstream("web", "web:80");
        alice = gateway.createUser("alice");
        gateway.siteService.create(alice, site("api.example.com", proxy("/api/", "web"), proxy("/orders/", "web"),
                staticFiles("/public/")).name("订单").build());
    }

    private void put(CurrentUser caller, PluginLocation location, String name, PluginCommand command) {
        gateway.pluginService.put(caller, location, name, command);
    }

    private PluginPreviewResult preview(CurrentUser caller, PluginLocation location, String name,
                                        PluginCommand command) {
        return gateway.pluginService.preview(caller, location, name, command);
    }

    /**
     * 统计全部规则,列表最多 20 条,放宽限制的排在前面。
     */
    @Test
    void previewCountsEveryRuleAndListsRelaxedFirst() {
        RuleCommand.RuleCommandBuilder[] rules = IntStream.range(0, 25)
                .mapToObj(i -> proxy("/p" + i + "/", "web")).toArray(RuleCommand.RuleCommandBuilder[]::new);
        gateway.createSite(site("many.example.com", rules).name("多").build());
        // 站点 2 的规则是 4 到 28,最后四条原来比全局要设置的更严格
        for (long ruleId = 25; ruleId <= 28; ruleId++) {
            put(gateway.admin, PluginLocation.rule(2, ruleId), "rate-limiting", rateLimit(10));
        }
        int loads = gateway.proxy.loads();
        int locks = gateway.lock.acquired();
        int transactions = gateway.transaction.begun();

        PluginPreviewResult preview = preview(gateway.admin, GLOBAL, "rate-limiting",
                enforced(Map.of("second", 100)));

        assertThat(preview).extracting(PluginPreviewResult::getAffectedSiteCount,
                        PluginPreviewResult::getAffectedRuleCount, PluginPreviewResult::getRelaxedRuleCount,
                        PluginPreviewResult::getReviewRuleCount, PluginPreviewResult::isTruncated)
                .containsExactly(2, 28, 4, 0, true);
        assertThat(preview.getChanges()).extracting(RuleChange::getRuleId).hasSize(PluginPreviewResult.MAX_CHANGES)
                .startsWith(25L, 26L, 27L, 28L, 1L, 2L, 3L, 4L);
        assertThat(impacts(preview.getChanges().get(0))).containsExactly(ChangeImpact.RELAXED);
        assertThat(impacts(preview.getChanges().get(4))).containsExactly(ChangeImpact.TIGHTENED);

        assertThat(gateway.proxy.loads()).as("预览不下发").isEqualTo(loads);
        assertThat(gateway.database.pluginConfigs.size()).as("预览不保存").isEqualTo(4);
        assertThat(gateway.lock.acquired()).as("预览不加锁,不排队").isEqualTo(locks);
        assertThat(gateway.transaction.begun()).isEqualTo(transactions);
    }

    /**
     * 删除站点的访问密钥:鉴权关闭,限流改为按 IP 计数,HTTP 改为跳转。
     */
    @Test
    void previewShowsDerivedChanges() {
        put(alice, SITE, "key-auth", override(Map.of()));
        put(alice, SITE, "rate-limiting", rateLimit(10));

        PluginPreviewResult preview = preview(alice, SITE, "key-auth", inherit());

        assertThat(preview).extracting(PluginPreviewResult::getAffectedSiteCount,
                        PluginPreviewResult::getAffectedRuleCount, PluginPreviewResult::getRelaxedRuleCount,
                        PluginPreviewResult::getReviewRuleCount, PluginPreviewResult::isTruncated)
                .as("STATIC 规则不适用访问密钥,不受影响").containsExactly(1, 2, 2, 0, false);
        assertThat(preview.getChanges()).extracting(RuleChange::getRuleId).containsExactly(1L, 2L);
        RuleChange first = preview.getChanges().getFirst();
        assertThat(first).extracting(RuleChange::getSiteId, RuleChange::getSiteName, RuleChange::getPath,
                        RuleChange::isRelaxed, RuleChange::isReview, RuleChange::getRateLimitByBefore,
                        RuleChange::getRateLimitByAfter, RuleChange::getHttpRedirectStatusBefore,
                        RuleChange::getHttpRedirectStatusAfter)
                .containsExactly(1L, "订单", "/api/", true, false, RateLimitBy.KEY, RateLimitBy.IP, 426, 308);
        assertThat(first.getPlugins()).as("限流的配置没有变,只列出有变化的插件").singleElement().satisfies(change -> {
            assertThat(change.getName()).isEqualTo("key-auth");
            assertThat(change.getImpact()).isEqualTo(ChangeImpact.RELAXED);
            assertThat(change.getBefore().isEnabled()).isTrue();
            assertThat(change.getBefore().getSource()).isEqualTo(PluginSource.SITE);
            assertThat(change.getAfter().isEnabled()).isFalse();
            assertThat(change.getAfter().getSource()).isEqualTo(PluginSource.NONE);
        });
        assertThat(gateway.pluginsOf(1).requiresKey()).as("只是预览").isTrue();

        PluginPreviewResult onRule = preview(alice, rule(1), "ip-restriction",
                override(Map.of("allow", List.of("10.0.0.0/8"))));
        assertThat(onRule.getAffectedRuleCount()).isEqualTo(1);
        assertThat(onRule.getRelaxedRuleCount()).isZero();
        assertThat(onRule.getChanges()).singleElement()
                .satisfies(change -> assertThat(impacts(change)).containsExactly(ChangeImpact.TIGHTENED));

        assertThat(preview(alice, SITE, "cors", inherit()).getChanges()).as("本来就没有设置").isEmpty();
    }

    /**
     * 放宽的在最前,其次是无法自动判断、需要人工核对的。这里三条规则的黑名单各不相同,同一次修改对它们的影响也不同。
     */
    @Test
    void previewListsRelaxedThenReviewThenTheRest() {
        put(gateway.admin, GLOBAL, "ip-restriction", deny("198.51.100.1"));
        put(alice, rule(1), "ip-restriction", deny("198.51.100.1"));
        put(alice, rule(3), "ip-restriction", deny("198.51.100.2"));

        PluginPreviewResult preview = preview(gateway.admin, GLOBAL, "ip-restriction", deny("198.51.100.2"));

        assertThat(preview.getChanges()).extracting(RuleChange::getRuleId, RuleChange::isRelaxed,
                        RuleChange::isReview, change -> impacts(change).getFirst())
                .containsExactly(
                        // 规则 3 自己已经有新的地址,只是少了原来的全局地址
                        tuple(3L, true, false, ChangeImpact.RELAXED),
                        // 规则 2 的黑名单换了一个地址
                        tuple(2L, false, true, ChangeImpact.REVIEW),
                        // 规则 1 自己保留着原来的地址,又多了新的
                        tuple(1L, false, false, ChangeImpact.TIGHTENED));
        assertThat(preview).extracting(PluginPreviewResult::getAffectedRuleCount,
                        PluginPreviewResult::getRelaxedRuleCount, PluginPreviewResult::getReviewRuleCount)
                .containsExactly(3, 1, 1);
        PluginChange relaxed = preview.getChanges().getFirst().getPlugins().getFirst();
        assertThat(relaxed.getBefore().getConfig())
                .isEqualTo(Map.of("allow", List.of(), "deny", List.of("198.51.100.1", "198.51.100.2")));
        assertThat(relaxed.getAfter().getConfig())
                .isEqualTo(Map.of("allow", List.of(), "deny", List.of("198.51.100.2")));
    }

    /**
     * 普通用户预览自己站点的黑名单时,变化前后的结果里都没有全局黑名单的地址。
     */
    @Test
    void previewHidesGlobalDenyListFromOwners() {
        put(gateway.admin, GLOBAL, "ip-restriction", deny("198.51.100.1"));

        PluginChange change = preview(alice, SITE, "ip-restriction", deny("192.0.2.1"))
                .getChanges().getFirst().getPlugins().getFirst();

        assertThat(change.getBefore().getConfig()).isEqualTo(Map.of("allow", List.of(), "deny", List.of()));
        assertThat(change.getAfter().getConfig())
                .isEqualTo(Map.of("allow", List.of(), "deny", List.of("192.0.2.1")));
        assertThat(change.getAfter().getGlobalDenyCount()).isEqualTo(1);
        assertThat(change.getAfter().getDenySources()).containsExactly(PluginSource.GLOBAL, PluginSource.SITE);
    }

    /**
     * 预览的请求与保存的请求一样校验,保存时不会才发现不能保存。
     */
    @Test
    void previewValidatesLikeSaving() {
        CurrentUser bob = gateway.createUser("bob");

        assertRejected(() -> preview(alice, SITE, "acl", inherit()), Type.NOT_FOUND, ErrorCode.NOT_FOUND);
        assertRejected(() -> preview(alice, rule(3), "key-auth", override(Map.of())),
                Type.INVALID, ErrorCode.VALIDATION_FAILED).withMessageContaining("不适用于 STATIC 规则");
        assertRejected(() -> preview(alice, SITE, "rate-limiting", override(Map.of("second", 0))),
                Type.INVALID, ErrorCode.VALIDATION_FAILED);
        assertRejected(() -> preview(alice, SITE, "rate-limiting", enforced(Map.of("second", 5))),
                Type.INVALID, ErrorCode.VALIDATION_FAILED);
        assertRejected(() -> preview(alice, rule(9), "rate-limiting", disabled()),
                Type.NOT_FOUND, ErrorCode.NOT_FOUND);
        assertRejected(() -> preview(bob, SITE, "rate-limiting", disabled()),
                Type.NOT_FOUND, ErrorCode.SITE_NOT_FOUND);
        assertRejected(() -> preview(alice, GLOBAL, "key-auth", inherit()), Type.FORBIDDEN, ErrorCode.FORBIDDEN);
        assertRejected(() -> preview(alice, GLOBAL, "rate-limiting", rateLimit(5)),
                Type.FORBIDDEN, ErrorCode.FORBIDDEN);

        // INHERIT 表示删除,带着配置说明调用方弄错了
        assertRejected(() -> preview(alice, SITE, "rate-limiting",
                        new PluginCommand(PluginMode.INHERIT, Map.of("second", 5), null)),
                Type.INVALID, ErrorCode.VALIDATION_FAILED).withMessageContaining("不能填写 config 和 enforced");
        assertRejected(() -> preview(gateway.admin, GLOBAL, "rate-limiting",
                        new PluginCommand(PluginMode.INHERIT, null, true)),
                Type.INVALID, ErrorCode.VALIDATION_FAILED);
        assertThat(gateway.proxy.checked()).as("没有通过校验的不用再生成配置").isEmpty();
    }

    /**
     * 预览通过就应该能保存:只改一个站点时,也要连同全局和其他站点的设置一起生成完整的配置来检查。
     */
    @Test
    void previewChecksTheCompleteConfiguration() {
        gateway.createSite("other.example.com", "/", "web");
        put(gateway.admin, PluginLocation.site(2), "rate-limiting", rateLimit(7));
        put(gateway.admin, GLOBAL, "request-size-limiting", override(Map.of("allowedPayloadSize", 8)));

        preview(alice, SITE, "rate-limiting", rateLimit(50));

        assertThat(gateway.proxy.checked()).singleElement().satisfies(checked -> {
            assertThat(pluginsOf(checked, 1).rateLimit().getSecond()).as("假设的设置").isEqualTo(50);
            assertThat(pluginsOf(checked, 1).requestSize()).as("全局的设置").isNotNull();
            assertThat(pluginsOf(checked, 4).rateLimit().getSecond()).as("其他站点的设置").isEqualTo(7);
        });
        assertThat(gateway.pluginsOf(1).rateLimit()).as("Kong 里的配置没有变").isNull();

        gateway.proxy.tooLargeIf = configuration -> true;
        assertRejected(() -> preview(alice, SITE, "rate-limiting", rateLimit(50)),
                Type.INVALID, ErrorCode.VALIDATION_FAILED).withMessageContaining("生成的 Kong 配置过大");
        assertRejected(() -> preview(gateway.admin, GLOBAL, "rate-limiting", rateLimit(50)),
                Type.INVALID, ErrorCode.VALIDATION_FAILED);
    }

}
