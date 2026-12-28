package com.fairylandfuture.gateway.application.service;

import com.fairylandfuture.gateway.application.contract.command.SiteCommand;
import com.fairylandfuture.gateway.application.contract.command.SiteCommand.RuleCommand;
import com.fairylandfuture.gateway.application.contract.result.site.CreatedSiteKey;
import com.fairylandfuture.gateway.application.contract.result.site.SiteResult;
import com.fairylandfuture.gateway.application.contract.result.site.SiteResult.RuleResult;
import com.fairylandfuture.gateway.application.testkit.FakeProxyServer.Mode;
import com.fairylandfuture.gateway.application.testkit.GatewayFixture;
import com.fairylandfuture.gateway.common.enums.ErrorCode;
import com.fairylandfuture.gateway.common.exception.DomainException.Type;
import com.fairylandfuture.gateway.common.exception.ProxyUnavailableException;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.EffectivePlugin;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.RulePlugins;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Map;

import static com.fairylandfuture.gateway.application.testkit.Commands.proxy;
import static com.fairylandfuture.gateway.application.testkit.Commands.rateLimit;
import static com.fairylandfuture.gateway.application.testkit.Commands.site;
import static com.fairylandfuture.gateway.application.testkit.Commands.staticFiles;
import static com.fairylandfuture.gateway.application.testkit.DomainAssertions.assertRejected;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 站点的限流、IP 黑白名单和访问密钥。
 */
class ProtectionTest {

    private final GatewayFixture gateway = new GatewayFixture();

    private static SiteCommand protectedSite(List<String> ipAllow, RuleCommand.RuleCommandBuilder rule) {
        return site("api.example.com", rule).name("接口").ipAllow(ipAllow).ipDeny(List.of("10.0.0.9")).build();
    }

    @BeforeEach
    void createBackend() {
        gateway.createUpstream("web", "web:80");
    }

    @Test
    void savesAndReturnsProtection() {
        SiteCommand command = protectedSite(List.of(" 10.0.0.0/8 ", "10.0.0.0/8", "2001:db8::1"),
                proxy("/", "web").requireKey(true).rateLimit(rateLimit(5, null, 100)));

        SiteResult created = gateway.siteService.create(gateway.admin, command);

        SiteResult listed = gateway.siteService.list(gateway.admin, null).getFirst();
        for (SiteResult result : List.of(created, gateway.siteService.get(1), listed)) {
            assertThat(result.getIpAllow()).as("去掉空格和重复的").containsExactly("10.0.0.0/8", "2001:db8::1");
            assertThat(result.getIpDeny()).containsExactly("10.0.0.9");
            RuleResult rule = result.getRules().getFirst();
            assertThat(rule.getRequireKey()).isTrue();
            assertThat(rule.getRateLimit()).usingRecursiveComparison().isEqualTo(rateLimit(5, null, 100));
        }
        assertThat(gateway.plugins.findBySite(1)).as("旧字段保存为本层的覆盖")
                .extracting(config -> config.getTarget() + " " + config.getPluginName() + " " + config.getMode()
                        + " " + config.getConfig().toMap())
                .containsExactly(
                        "站点 1 ip-restriction OVERRIDE {allow=[10.0.0.0/8, 2001:db8::1], deny=[10.0.0.9]}",
                        "站点 1 的规则 1 key-auth OVERRIDE {}",
                        "站点 1 的规则 1 rate-limiting OVERRIDE {second=5, hour=100}");
        RulePlugins delivered = gateway.pluginsOf(1);
        assertThat(delivered.ipAccess().getAllow()).containsExactly("10.0.0.0/8", "2001:db8::1");
        assertThat(delivered.ipAccess().getDeny()).containsExactly("10.0.0.9");
        assertThat(delivered.requiresKey()).isTrue();
        assertThat(delivered.rateLimit().toMap()).isEqualTo(Map.of("second", 5, "hour", 100));
        gateway.reconcile();
        assertThat(gateway.proxy.loads()).as("自动修复读到的与下发时相同,不重复下发").isEqualTo(2);
    }

    @Test
    void updateReplacesProtection() {
        gateway.createSite(protectedSite(List.of("10.0.0.0/8"),
                proxy("/", "web").requireKey(true).rateLimit(rateLimit(null, 5, null))));

        SiteResult updated = gateway.siteService.update(gateway.admin, 1,
                site("api.example.com", proxy("/", "web")).build());

        assertThat(updated.getIpAllow()).isEmpty();
        assertThat(updated.getIpDeny()).isEmpty();
        assertThat(updated.getRules().getFirst().getRequireKey()).isFalse();
        assertThat(updated.getRules().getFirst().getRateLimit()).isNull();
        assertThat(gateway.pluginsOf(1).getPlugins()).as("下发的配置里没有启用的插件")
                .noneMatch(EffectivePlugin::isEnabled);
        assertThat(gateway.database.pluginConfigs.size()).as("旧字段为空表示恢复继承,删除本层的覆盖").isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "10.0.0.0/33", "example.com", "10.0.0", "10.0.0.1-10.0.0.9", "2001:db8::/129"})
    void rejectsInvalidIp(String ip) {
        assertRejected(() -> gateway.createSite(protectedSite(List.of(ip), proxy("/", "web"))),
                Type.INVALID, ErrorCode.VALIDATION_FAILED).withMessageContaining("IP 或网段的格式不正确");
        assertThat(gateway.database.sites.size()).isZero();
    }

    @ParameterizedTest
    @CsvSource(nullValues = "-", value = {"-,-,-", "0,-,-", "-,-1,-", "10,5,-", "10,-,5"})
    void rejectsInvalidRateLimit(Integer second, Integer minute, Integer hour) {
        assertRejected(() -> gateway.createSite(protectedSite(List.of(),
                        proxy("/", "web").rateLimit(rateLimit(second, minute, hour)))),
                Type.INVALID, ErrorCode.VALIDATION_FAILED).withMessageContaining("限流");
        assertThat(gateway.database.sites.size()).isZero();
    }

    @Test
    void staticRulesCannotRequireKey() {
        assertRejected(() -> gateway.createSite(site("a.example.com", staticFiles("/").requireKey(true)).build()),
                Type.INVALID, ErrorCode.VALIDATION_FAILED).withMessageContaining("requireKey");
    }

    @Test
    void createsAndDeletesSiteKey() {
        gateway.createSite("a.example.com", "/", "web");
        gateway.audit.clear();

        CreatedSiteKey created = gateway.siteKeyService.create(1, "ci");

        String key = created.getKey();
        String prefix = key.substring(0, 10);
        assertThat(key).startsWith("gsk_");
        assertThat(gateway.configuration().getAccessKeys()).singleElement().satisfies(delivered -> {
            assertThat(delivered.getId()).isEqualTo(created.getId());
            assertThat(delivered.getSiteId()).isEqualTo(1);
            assertThat(delivered.getSecret().getValue()).as("Kong 要用完整的密钥验证").isEqualTo(key);
        });
        assertThat(gateway.siteKeyService.list(1)).singleElement().satisfies(listed -> {
            assertThat(listed.getName()).isEqualTo("ci");
            assertThat(listed.getPrefix()).as("之后只能看到开头几位").isEqualTo(prefix);
        });
        assertThat(gateway.audit.notes()).as("操作日志的说明里没有完整的密钥")
                .containsExactly("访问密钥 ci(" + prefix + "…)");

        gateway.siteKeyService.delete(1, created.getId());

        assertThat(gateway.configuration().getAccessKeys()).isEmpty();
        assertThat(gateway.siteKeyService.list(1)).isEmpty();
        assertThat(gateway.audit.notes()).hasSize(2).last().isEqualTo("访问密钥 ci(" + prefix + "…)");
    }

    @Test
    void keysBelongToOneSite() {
        gateway.createSite("a.example.com", "/", "web");
        gateway.createSite("b.example.com", "/", "web");
        gateway.siteKeyService.create(1, "ci");

        assertRejected(() -> gateway.siteKeyService.delete(2, 1), Type.NOT_FOUND, ErrorCode.NOT_FOUND);
        assertRejected(() -> gateway.siteKeyService.create(9, "ci"), Type.NOT_FOUND, ErrorCode.SITE_NOT_FOUND);
        assertRejected(() -> gateway.siteKeyService.list(9), Type.NOT_FOUND, ErrorCode.SITE_NOT_FOUND);
        assertThat(gateway.siteKeys.findAll(1)).hasSize(1);

        gateway.siteService.delete(1);

        assertThat(gateway.siteKeys.findAllWithSecret()).isEmpty();
        assertThat(gateway.configuration().getAccessKeys()).isEmpty();
    }

    @Test
    void rollsBackKeyWhenKongFails() {
        gateway.createSite("a.example.com", "/", "web");
        gateway.proxy.mode = Mode.UNAVAILABLE;

        assertThatThrownBy(() -> gateway.siteKeyService.create(1, "ci")).isInstanceOf(ProxyUnavailableException.class);

        assertThat(gateway.siteKeys.findAll(1)).isEmpty();
    }
}
