package com.fairylandfuture.gateway.application.service;

import com.fairylandfuture.gateway.application.contract.command.PluginCommand;
import com.fairylandfuture.gateway.application.contract.result.plugin.EffectivePluginResult;
import com.fairylandfuture.gateway.application.contract.result.plugin.EffectivePluginsResult;
import com.fairylandfuture.gateway.application.contract.result.plugin.PluginConfigResult;
import com.fairylandfuture.gateway.application.contract.result.plugin.PluginDefinitionResult;
import com.fairylandfuture.gateway.application.contract.result.plugin.PluginDefinitionResult.FieldResult;
import com.fairylandfuture.gateway.application.contract.shared.CurrentUser;
import com.fairylandfuture.gateway.application.contract.shared.PluginLocation;
import com.fairylandfuture.gateway.application.testkit.FakeProxyServer.Mode;
import com.fairylandfuture.gateway.application.testkit.GatewayFixture;
import com.fairylandfuture.gateway.common.enums.ErrorCode;
import com.fairylandfuture.gateway.common.enums.PluginFieldType;
import com.fairylandfuture.gateway.common.enums.PluginMode;
import com.fairylandfuture.gateway.common.enums.PluginScope;
import com.fairylandfuture.gateway.common.enums.PluginSource;
import com.fairylandfuture.gateway.common.enums.RateLimitBy;
import com.fairylandfuture.gateway.common.enums.SiteRuleType;
import com.fairylandfuture.gateway.common.exception.DomainException.Type;
import com.fairylandfuture.gateway.common.exception.ProxyRejectedException;
import com.fairylandfuture.gateway.common.exception.ProxyUnavailableException;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.RulePlugins;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static com.fairylandfuture.gateway.application.testkit.Commands.disabled;
import static com.fairylandfuture.gateway.application.testkit.Commands.enforced;
import static com.fairylandfuture.gateway.application.testkit.Commands.inherit;
import static com.fairylandfuture.gateway.application.testkit.Commands.override;
import static com.fairylandfuture.gateway.application.testkit.Commands.proxy;
import static com.fairylandfuture.gateway.application.testkit.Commands.site;
import static com.fairylandfuture.gateway.application.testkit.Commands.staticFiles;
import static com.fairylandfuture.gateway.application.testkit.DomainAssertions.assertRejected;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

/**
 * 插件的目录、全局、站点和规则三层的设置,以及规则最终生效的结果。
 * 每个插件的配置怎样校验、三层怎样继承,由 gateway-domain 的 PluginConfigTest 和 PluginResolverTest 验证;
 * 这里验证用例把哪一层、哪种规则、谁在调用交给了它们,以及保存、下发和回滚。
 */
class PluginServiceTest {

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

    private static PluginCommand ipRestriction(String list, String... addresses) {
        return override(Map.of(list, List.of(addresses)));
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

    private PluginConfigResult put(CurrentUser caller, PluginLocation location, String name, PluginCommand command) {
        return gateway.pluginService.put(caller, location, name, command);
    }

    private List<String> names(CurrentUser caller, PluginLocation location) {
        return gateway.pluginService.list(caller, location).stream().map(PluginConfigResult::getName).toList();
    }

    private EffectivePluginResult effective(CurrentUser caller, long ruleId, String name) {
        return gateway.pluginService.effective(caller, 1, ruleId).getPlugins().stream()
                .filter(plugin -> plugin.getName().equals(name)).findFirst().orElseThrow();
    }

    // ---------- 目录 ----------

    @Test
    void catalogListsScopesTheCallerCanUse() {
        assertThat(gateway.pluginService.catalog(alice))
                .extracting(PluginDefinitionResult::getName, PluginDefinitionResult::getScopes,
                        PluginDefinitionResult::getRuleTypes)
                .containsExactly(
                        tuple("ip-restriction", List.of(PluginScope.SITE, PluginScope.RULE),
                                List.of(SiteRuleType.PROXY, SiteRuleType.STATIC)),
                        tuple("key-auth", List.of(PluginScope.SITE, PluginScope.RULE), List.of(SiteRuleType.PROXY)),
                        tuple("rate-limiting", List.of(PluginScope.SITE, PluginScope.RULE),
                                List.of(SiteRuleType.PROXY, SiteRuleType.STATIC)),
                        tuple("cors", List.of(PluginScope.SITE, PluginScope.RULE),
                                List.of(SiteRuleType.PROXY, SiteRuleType.STATIC)),
                        tuple("request-size-limiting", List.of(PluginScope.SITE, PluginScope.RULE),
                                List.of(SiteRuleType.PROXY, SiteRuleType.STATIC)));
        assertThat(gateway.pluginService.catalog(gateway.admin))
                .extracting(PluginDefinitionResult::getName, PluginDefinitionResult::getScopes)
                .as("管理员还能设置全局;key-auth 不能设置在全局上").containsExactly(
                        tuple("ip-restriction", List.of(PluginScope.GLOBAL, PluginScope.SITE, PluginScope.RULE)),
                        tuple("key-auth", List.of(PluginScope.SITE, PluginScope.RULE)),
                        tuple("rate-limiting", List.of(PluginScope.GLOBAL, PluginScope.SITE, PluginScope.RULE)),
                        tuple("cors", List.of(PluginScope.GLOBAL, PluginScope.SITE, PluginScope.RULE)),
                        tuple("request-size-limiting", List.of(PluginScope.GLOBAL, PluginScope.SITE, PluginScope.RULE)));
    }

    @Test
    void schemaDescribesTheFieldsOfOnePlugin() {
        PluginDefinitionResult schema = gateway.pluginService.schema(alice, "request-size-limiting");

        assertThat(schema.getTitle()).isEqualTo("请求大小限制");
        assertThat(schema.getScopes()).doesNotContain(PluginScope.GLOBAL);
        assertThat(schema.getFields())
                .extracting(FieldResult::getName, FieldResult::getType, FieldResult::isRequired,
                        FieldResult::getDefaultValue, FieldResult::getMinimum, FieldResult::getOptions)
                .containsExactly(
                        tuple("allowedPayloadSize", PluginFieldType.INTEGER, true, 128, 1L, List.of()),
                        tuple("sizeUnit", PluginFieldType.ENUM, false, "megabytes", null,
                                List.of("megabytes", "kilobytes", "bytes")));
        assertThat(gateway.pluginService.schema(gateway.admin, "request-size-limiting").getScopes())
                .contains(PluginScope.GLOBAL);
        // acl 是 Kong 自带的插件,网关自己用它限定访问密钥属于哪个站点,不开放给调用方
        assertRejected(() -> gateway.pluginService.schema(alice, "acl"), Type.NOT_FOUND, ErrorCode.NOT_FOUND)
                .withMessage("插件不存在:acl");
    }

    // ---------- 设置和生效结果 ----------

    /**
     * 设计文档的例子:站点每秒 50 次,规则 2 禁用后再恢复继承。
     */
    @Test
    void ruleInheritsSiteSetting() {
        Instant before = Instant.now();

        PluginConfigResult saved = put(alice, SITE, "rate-limiting", rateLimit(50));

        assertThat(saved).usingRecursiveComparison().ignoringFields("updatedAt").isEqualTo(new PluginConfigResult(
                "rate-limiting", PluginScope.SITE, 1L, null, PluginMode.OVERRIDE, false, Map.of("second", 50), false,
                null, null));
        assertThat(saved.getUpdatedAt()).isAfterOrEqualTo(before);
        assertThat(List.of(1L, 2L, 3L)).as("两条 PROXY 规则和一条 STATIC 规则都继承站点的限流")
                .allSatisfy(ruleId -> assertThat(gateway.pluginsOf(ruleId).rateLimit().getSecond()).isEqualTo(50));

        PluginConfigResult disabled = put(alice, rule(2), "rate-limiting", disabled());
        assertThat(disabled.getRuleId()).isEqualTo(2);
        assertThat(disabled.getMode()).isEqualTo(PluginMode.DISABLED);
        assertThat(disabled.getConfig()).isNull();
        assertThat(gateway.pluginsOf(2).rateLimit()).as("规则 2 禁用后不再下发限流").isNull();
        assertThat(gateway.pluginsOf(1).rateLimit()).isNotNull();
        assertThat(effective(alice, 2, "rate-limiting"))
                .extracting(EffectivePluginResult::getMode, EffectivePluginResult::isEnabled,
                        EffectivePluginResult::getSource)
                .containsExactly(PluginMode.DISABLED, false, PluginSource.RULE);

        gateway.pluginService.delete(alice, rule(2), "rate-limiting");

        EffectivePluginsResult effective = gateway.pluginService.effective(alice, 1, 2);
        assertThat(effective).extracting(EffectivePluginsResult::getSiteId, EffectivePluginsResult::getRuleId,
                        EffectivePluginsResult::getPath, EffectivePluginsResult::getType,
                        EffectivePluginsResult::getRateLimitBy, EffectivePluginsResult::getHttpRedirectStatus)
                .containsExactly(1L, 2L, "/orders/", SiteRuleType.PROXY, RateLimitBy.IP, 308);
        assertThat(effective.getPlugins())
                .extracting(EffectivePluginResult::getName, EffectivePluginResult::getMode,
                        EffectivePluginResult::isEnabled, EffectivePluginResult::getSource,
                        EffectivePluginResult::getEnforced, EffectivePluginResult::getConfig)
                .containsExactly(
                        // ip-restriction 的两个名单各有来源,不用 source 和 enforced
                        tuple("ip-restriction", PluginMode.INHERIT, false, null, null, null),
                        tuple("key-auth", PluginMode.INHERIT, false, PluginSource.NONE, false, null),
                        tuple("rate-limiting", PluginMode.INHERIT, true, PluginSource.SITE, false,
                                Map.of("second", 50)),
                        tuple("cors", PluginMode.INHERIT, false, PluginSource.NONE, false, null),
                        tuple("request-size-limiting", PluginMode.INHERIT, false, PluginSource.NONE, false, null));
        assertThat(gateway.pluginsOf(2).rateLimit().getSecond()).isEqualTo(50);
        assertThat(names(alice, SITE)).containsExactly("rate-limiting");
        assertThat(names(alice, rule(2))).as("继承来的不算规则自己的设置").isEmpty();
    }

    /**
     * 规则只追加 deny 时继承站点的白名单,同时提交 allow: [] 时清空。两种写法保存的内容不同,都要下发。
     */
    @Test
    void omittedAllowInheritsAndEmptyAllowClears() {
        put(alice, SITE, "ip-restriction", ipRestriction("allow", "203.0.113.0/24"));

        put(alice, rule(1), "ip-restriction", ipRestriction("deny", "192.0.2.1"));

        assertThat(gateway.pluginService.list(alice, rule(1))).singleElement()
                .satisfies(config -> assertThat(config.getConfig()).as("没有填写的 allow 不保存,也不返回")
                        .isEqualTo(Map.of("deny", List.of("192.0.2.1"))));
        assertThat(effective(alice, 1, "ip-restriction")).satisfies(ip -> {
            assertThat(ip.getConfig()).isEqualTo(Map.of("allow", List.of("203.0.113.0/24"),
                    "deny", List.of("192.0.2.1")));
            assertThat(ip.getAllowSource()).isEqualTo(PluginSource.SITE);
            assertThat(ip.getDenySources()).containsExactly(PluginSource.RULE);
        });
        assertThat(gateway.pluginsOf(1).ipAccess().getAllow()).containsExactly("203.0.113.0/24");
        int loads = gateway.proxy.loads();

        put(alice, rule(1), "ip-restriction",
                override(Map.of("allow", List.of(), "deny", List.of("192.0.2.1"))));

        assertThat(gateway.proxy.loads()).as("allow: [] 与不填写不是同一个设置").isEqualTo(loads + 1);
        assertThat(effective(alice, 1, "ip-restriction")).satisfies(ip -> {
            assertThat(ip.getConfig()).isEqualTo(Map.of("allow", List.of(), "deny", List.of("192.0.2.1")));
            assertThat(ip.getAllowSource()).isEqualTo(PluginSource.RULE);
        });
        RulePlugins delivered = gateway.pluginsOf(1);
        assertThat(delivered.ipAccess().getAllow()).isEmpty();
        assertThat(delivered.ipAccess().getDeny()).containsExactly("192.0.2.1");
        assertThat(gateway.pluginsOf(2).ipAccess().getAllow()).as("其他规则仍然继承站点的白名单")
                .containsExactly("203.0.113.0/24");
        gateway.reconcile();
        assertThat(gateway.proxy.loads()).as("自动修复读到的与下发时相同").isEqualTo(loads + 1);
    }

    @Test
    void unchangedSettingsAreNotPublishedAgain() {
        put(alice, SITE, "rate-limiting", rateLimit(50));
        int loads = gateway.proxy.loads();
        Instant updatedAt = gateway.database.pluginConfigs.get(1).updatedAt;

        // JSON 里的 50.0 是同一个数
        PluginConfigResult again = put(alice, SITE, "rate-limiting", override(Map.of("second", 50.0)));

        assertThat(again.getConfig()).isEqualTo(Map.of("second", 50));
        assertThat(gateway.proxy.loads()).isEqualTo(loads);
        assertThat(gateway.database.pluginConfigs.get(1).updatedAt).as("没有变化时不保存").isEqualTo(updatedAt);

        gateway.pluginService.delete(alice, SITE, "rate-limiting");
        gateway.pluginService.delete(alice, SITE, "rate-limiting");

        assertThat(gateway.proxy.loads()).as("重复删除不重新下发").isEqualTo(loads + 1);
        assertThat(gateway.database.pluginConfigs.size()).isZero();
    }

    @Test
    void rejectsInvalidSettings() {
        int loads = gateway.proxy.loads();
        Map<String, Object> explicitNull = new HashMap<>();
        explicitNull.put("allow", null);

        assertRejected(() -> put(alice, SITE, "acl", override(Map.of())), Type.NOT_FOUND, ErrorCode.NOT_FOUND);
        assertRejected(() -> put(alice, rule(3), "key-auth", override(Map.of())),
                Type.INVALID, ErrorCode.VALIDATION_FAILED).withMessageContaining("不适用于 STATIC 规则");
        assertRejected(() -> put(alice, SITE, "rate-limiting", enforced(Map.of("second", 5))),
                Type.INVALID, ErrorCode.VALIDATION_FAILED)
                .satisfies(e -> assertThat(e.getDetails())
                        .isEqualTo(Map.of("plugin", "rate-limiting", "field", "enforced")));
        assertRejected(() -> put(alice, SITE, "rate-limiting", inherit()), Type.INVALID, ErrorCode.VALIDATION_FAILED)
                .as("恢复继承要用删除").satisfies(e -> assertThat(e.getDetails()).containsEntry("field", "mode"));
        assertRejected(() -> put(alice, SITE, "ip-restriction", override(explicitNull)),
                Type.INVALID, ErrorCode.VALIDATION_FAILED)
                .satisfies(e -> assertThat(e.getDetails())
                        .isEqualTo(Map.of("plugin", "ip-restriction", "field", "allow")));
        assertRejected(() -> put(alice, SITE, "rate-limiting", override(Map.of("seconds", 5))),
                Type.INVALID, ErrorCode.VALIDATION_FAILED).as("不认识的字段");
        assertRejected(() -> put(gateway.admin, GLOBAL, "key-auth", override(Map.of())),
                Type.INVALID, ErrorCode.VALIDATION_FAILED).withMessageContaining("不能设置在全局上");
        assertRejected(() -> put(gateway.admin, GLOBAL, "rate-limiting", disabled()),
                Type.INVALID, ErrorCode.VALIDATION_FAILED).withMessageContaining("全局只能设置 OVERRIDE");
        assertRejected(() -> put(gateway.admin, GLOBAL, "ip-restriction", ipRestriction("allow", "10.0.0.0/8")),
                Type.INVALID, ErrorCode.VALIDATION_FAILED).withMessageContaining("只能设置不为空的 deny");

        assertThat(gateway.database.pluginConfigs.size()).isZero();
        assertThat(gateway.proxy.loads()).isEqualTo(loads);
    }

    /**
     * 接口层的 AccessInterceptor 先检查一次站点的所有者,用例在锁里再核对:别人的站点与不存在的站点一样。
     */
    @Test
    void settingsAreOnlyReachableThroughTheCallersOwnSite() {
        CurrentUser bob = gateway.createUser("bob");
        gateway.createSite("other.example.com", "/", "web");
        PluginLocation foreignRule = PluginLocation.rule(1, 4);

        assertRejected(() -> put(alice, rule(9), "rate-limiting", rateLimit(5)), Type.NOT_FOUND, ErrorCode.NOT_FOUND)
                .withMessageContaining("规则不存在或不属于该站点:9");
        assertRejected(() -> put(gateway.admin, foreignRule, "rate-limiting", rateLimit(5)),
                Type.NOT_FOUND, ErrorCode.NOT_FOUND).as("规则 4 属于站点 2");
        assertRejected(() -> put(gateway.admin, PluginLocation.site(9), "rate-limiting", rateLimit(5)),
                Type.NOT_FOUND, ErrorCode.SITE_NOT_FOUND);
        assertRejected(() -> put(bob, SITE, "rate-limiting", rateLimit(5)), Type.NOT_FOUND, ErrorCode.SITE_NOT_FOUND);
        assertRejected(() -> gateway.pluginService.list(bob, SITE), Type.NOT_FOUND, ErrorCode.SITE_NOT_FOUND);
        assertRejected(() -> gateway.pluginService.delete(bob, rule(1), "rate-limiting"),
                Type.NOT_FOUND, ErrorCode.SITE_NOT_FOUND);
        assertRejected(() -> gateway.pluginService.effective(bob, 1, 1), Type.NOT_FOUND, ErrorCode.SITE_NOT_FOUND);
        assertRejected(() -> gateway.pluginService.effective(alice, 1, 4), Type.NOT_FOUND, ErrorCode.NOT_FOUND);
        assertRejected(() -> gateway.pluginService.delete(alice, SITE, "acl"), Type.NOT_FOUND, ErrorCode.NOT_FOUND);

        assertRejected(() -> put(alice, GLOBAL, "rate-limiting", rateLimit(5)), Type.FORBIDDEN, ErrorCode.FORBIDDEN);
        assertRejected(() -> gateway.pluginService.list(alice, GLOBAL), Type.FORBIDDEN, ErrorCode.FORBIDDEN);
        assertRejected(() -> gateway.pluginService.delete(alice, GLOBAL, "rate-limiting"),
                Type.FORBIDDEN, ErrorCode.FORBIDDEN);
        assertThat(gateway.database.pluginConfigs.size()).isZero();

        put(gateway.admin, rule(1), "rate-limiting", rateLimit(5));
        assertThat(names(alice, rule(1))).as("管理员可以设置任何人的站点").containsExactly("rate-limiting");
    }

    /**
     * 强制时下级的设置保留,标为被覆盖。普通用户只能看到全局黑名单的条数,看不到地址。
     */
    @Test
    void enforcedGlobalSettings() {
        put(alice, SITE, "rate-limiting", rateLimit(10));
        put(alice, SITE, "ip-restriction", ipRestriction("deny", "192.0.2.1"));

        PluginConfigResult global = put(gateway.admin, GLOBAL, "rate-limiting", enforced(Map.of("second", 100)));
        put(gateway.admin, GLOBAL, "ip-restriction", enforced(Map.of("deny", List.of("198.51.100.0/24"))));

        assertThat(global).extracting(PluginConfigResult::getScope, PluginConfigResult::getSiteId,
                        PluginConfigResult::isEnforced, PluginConfigResult::isOverriddenByEnforced)
                .as("全局的设置自己不算被覆盖").containsExactly(PluginScope.GLOBAL, null, true, false);
        assertThat(gateway.pluginService.list(alice, SITE))
                .extracting(PluginConfigResult::getName, PluginConfigResult::isOverriddenByEnforced,
                        PluginConfigResult::getGlobalDenyEnforced, PluginConfigResult::getConfig)
                .as("按插件目录的顺序,不是保存的顺序").containsExactly(
                        // 黑名单是合并的,站点的名单仍然起作用,所以不算被覆盖
                        tuple("ip-restriction", false, true, Map.of("deny", List.of("192.0.2.1"))),
                        tuple("rate-limiting", true, null, Map.of("second", 10)));
        assertThat(gateway.pluginService.list(gateway.admin, GLOBAL))
                .extracting(PluginConfigResult::getName, PluginConfigResult::isEnforced)
                .containsExactly(tuple("ip-restriction", true), tuple("rate-limiting", true));

        put(alice, rule(1), "ip-restriction", disabled());

        assertThat(effective(alice, 1, "ip-restriction")).satisfies(ip -> {
            assertThat(ip.getMode()).isEqualTo(PluginMode.DISABLED);
            assertThat(ip.isEnabled()).as("规则禁用了,强制的全局黑名单仍然生效").isTrue();
            assertThat(ip.getConfig()).as("普通用户看不到全局黑名单的地址")
                    .isEqualTo(Map.of("allow", List.of(), "deny", List.of()));
            assertThat(ip.getAllowSource()).isEqualTo(PluginSource.RULE);
            assertThat(ip.getDenySources()).containsExactly(PluginSource.GLOBAL);
            assertThat(ip.getEnforcedFields()).containsExactly("deny");
            assertThat(ip.getGlobalDenyCount()).isEqualTo(1);
        });
        assertThat(effective(gateway.admin, 1, "ip-restriction").getConfig())
                .isEqualTo(Map.of("allow", List.of(), "deny", List.of("198.51.100.0/24")));
        assertThat(effective(alice, 2, "ip-restriction").getConfig()).as("站点自己的黑名单看得到")
                .isEqualTo(Map.of("allow", List.of(), "deny", List.of("192.0.2.1")));
        assertThat(effective(alice, 1, "rate-limiting"))
                .extracting(EffectivePluginResult::getSource, EffectivePluginResult::getEnforced,
                        EffectivePluginResult::getConfig)
                .containsExactly(PluginSource.GLOBAL, true, Map.of("second", 100));
        RulePlugins delivered = gateway.pluginsOf(1);
        assertThat(delivered.ipAccess().getDeny()).containsExactly("198.51.100.0/24");
        assertThat(delivered.rateLimit().getSecond()).isEqualTo(100);

        gateway.pluginService.delete(gateway.admin, GLOBAL, "rate-limiting");

        assertThat(gateway.pluginService.list(alice, SITE))
                .filteredOn(config -> config.getName().equals("rate-limiting")).singleElement()
                .satisfies(config -> assertThat(config.isOverriddenByEnforced()).isFalse());
        assertThat(gateway.pluginsOf(1).rateLimit().getSecond()).as("解除强制后站点的设置恢复").isEqualTo(10);
    }

    /**
     * 最终结果里只有适用于规则类型的插件;限流按什么计数、HTTP 怎样跳转由是否需要访问密钥决定。
     */
    @Test
    void effectiveResultFollowsTheRuleTypeAndKeyAuth() {
        put(alice, SITE, "key-auth", override(Map.of()));
        assertThat(gateway.pluginService.effective(alice, 1, 1).getRateLimitBy()).as("不限流").isNull();
        put(alice, SITE, "rate-limiting", rateLimit(10));

        EffectivePluginsResult proxied = gateway.pluginService.effective(alice, 1, 1);
        EffectivePluginsResult files = gateway.pluginService.effective(alice, 1, 3);

        assertThat(proxied.getRateLimitBy()).isEqualTo(RateLimitBy.KEY);
        assertThat(proxied.getHttpRedirectStatus()).as("带着密钥的请求不能跟着跳转重发").isEqualTo(426);
        assertThat(files.getType()).isEqualTo(SiteRuleType.STATIC);
        assertThat(files.getPlugins()).extracting(EffectivePluginResult::getName).as("key-auth 不适用于 STATIC 规则")
                .containsExactly("ip-restriction", "rate-limiting", "cors", "request-size-limiting");
        assertThat(files.getRateLimitBy()).isEqualTo(RateLimitBy.IP);
        assertThat(files.getHttpRedirectStatus()).isEqualTo(308);
        assertThat(gateway.pluginsOf(3).requiresKey()).isFalse();
        assertThat(gateway.pluginsOf(1).requiresKey()).isTrue();

        gateway.siteService.create(alice, site("plain.example.com", proxy("/", "web")).forceHttps(false).build());
        assertThat(gateway.pluginService.effective(alice, 2, 4).getHttpRedirectStatus()).as("不强制 HTTPS").isNull();
    }

    // ---------- 下发失败和操作日志 ----------

    @Test
    void rollsBackSettingWhenKongFails() {
        put(alice, SITE, "rate-limiting", rateLimit(50));
        gateway.proxy.mode = Mode.UNAVAILABLE;

        assertThatThrownBy(() -> put(alice, SITE, "rate-limiting", rateLimit(5)))
                .isInstanceOf(ProxyUnavailableException.class);
        assertThatThrownBy(() -> gateway.pluginService.delete(alice, SITE, "rate-limiting"))
                .isInstanceOf(ProxyUnavailableException.class);
        gateway.proxy.mode = Mode.REJECT;
        assertThatThrownBy(() -> put(alice, rule(1), "key-auth", override(Map.of())))
                .isInstanceOf(ProxyRejectedException.class);

        gateway.proxy.mode = Mode.ACCEPT;
        assertThat(gateway.pluginService.list(alice, SITE)).singleElement()
                .satisfies(config -> assertThat(config.getConfig()).isEqualTo(Map.of("second", 50)));
        assertThat(names(alice, rule(1))).isEmpty();
        assertThat(gateway.pluginsOf(1).rateLimit().getSecond()).isEqualTo(50);
    }

    @Test
    void describesEachChangeForTheAuditLog() {
        gateway.audit.clear();

        put(alice, SITE, "rate-limiting", rateLimit(50));
        put(alice, SITE, "rate-limiting", rateLimit(50));
        put(alice, rule(2), "rate-limiting", disabled());
        put(gateway.admin, GLOBAL, "rate-limiting", rateLimit(100));
        put(gateway.admin, GLOBAL, "rate-limiting", enforced(Map.of("second", 100)));
        gateway.pluginService.delete(alice, rule(2), "rate-limiting");
        gateway.pluginService.delete(gateway.admin, GLOBAL, "rate-limiting");

        assertThat(gateway.audit.notes()).containsExactly(
                "插件 rate-limiting:站点 1设置为覆盖",
                // 没有变化的请求也是一次操作
                "插件 rate-limiting:站点 1设置为覆盖",
                "插件 rate-limiting:站点 1 的规则 2设置为禁用",
                "插件 rate-limiting:全局设置为覆盖",
                "插件 rate-limiting:全局设置为强制覆盖",
                "插件 rate-limiting:站点 1 的规则 2恢复继承",
                "插件 rate-limiting:全局恢复继承");
    }
}
