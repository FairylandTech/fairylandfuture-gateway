package com.fairylandfuture.gateway.application.service;

import com.fairylandfuture.gateway.application.contract.command.PluginCommand;
import com.fairylandfuture.gateway.application.contract.command.SiteCommand;
import com.fairylandfuture.gateway.application.contract.command.SiteCommand.RuleCommand;
import com.fairylandfuture.gateway.application.contract.result.site.SiteResult;
import com.fairylandfuture.gateway.application.contract.result.site.SiteResult.RuleResult;
import com.fairylandfuture.gateway.application.contract.shared.CurrentUser;
import com.fairylandfuture.gateway.application.contract.shared.PluginLocation;
import com.fairylandfuture.gateway.application.testkit.FakeProxyServer.Mode;
import com.fairylandfuture.gateway.application.testkit.GatewayFixture;
import com.fairylandfuture.gateway.common.enums.ErrorCode;
import com.fairylandfuture.gateway.common.enums.PluginMode;
import com.fairylandfuture.gateway.common.enums.SiteRuleType;
import com.fairylandfuture.gateway.common.exception.DomainException.Type;
import com.fairylandfuture.gateway.common.exception.ProxyRejectedException;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.RulePlugins;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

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
 * 站点接口里与插件有关的部分:新建时一起提交的 initialPlugins、修改时的 preservePlugins,以及 0.2.x 的访问控制字段。
 * 旧字段怎样保存为覆盖、为空时怎样删除,见 ProtectionTest。
 */
class PluginSiteTest {

    private static final PluginLocation SITE = PluginLocation.site(1);
    private static final PluginCommand KEY_AUTH = override(Map.of());

    private final GatewayFixture gateway = new GatewayFixture();

    private CurrentUser alice;

    private static PluginLocation rule(long ruleId) {
        return PluginLocation.rule(1, ruleId);
    }

    private static RuleCommand.RuleCommandBuilder proxied(String path) {
        return proxy(path, "web");
    }

    /**
     * 新建一个带着 initialPlugins 的站点:站点上是 site,唯一的规则 /private/ 上是 rule。
     */
    private static SiteCommand.SiteCommandBuilder protectedSite(Map<String, PluginCommand> site,
                                                                Map<String, PluginCommand> rule) {
        return site("private.example.com", proxied("/private/").initialPlugins(rule)).name("订单接口")
                .initialPlugins(site);
    }

    /**
     * 站点 1 属于 alice:规则 1(/api/)和 2(/orders/)是 PROXY,规则 3(/public/)是 STATIC。
     */
    @BeforeEach
    void createSite() {
        gateway.createUpstream("web", "web:80");
        alice = gateway.createUser("alice");
        gateway.siteService.create(alice, site("api.example.com", proxied("/api/"), proxied("/orders/"),
                staticFiles("/public/")).name("订单").build());
    }

    private void put(PluginLocation location, String name, PluginCommand command) {
        gateway.pluginService.put(alice, location, name, command);
    }

    /**
     * 新的管理页面的做法:带着 preservePlugins 提交站点 1 的全部规则。
     */
    private SiteResult update(RuleCommand.RuleCommandBuilder... rules) {
        return gateway.siteService.update(alice, 1, preserving(rules).build());
    }

    private SiteCommand.SiteCommandBuilder preserving(RuleCommand.RuleCommandBuilder... rules) {
        return site("api.example.com", rules).name("订单").preservePlugins(true);
    }

    /**
     * 保存的全部插件设置,按保存的顺序,每条为“位置 插件 模式”。
     */
    private List<String> settings() {
        return gateway.plugins.findAll().stream()
                .map(config -> config.getTarget() + " " + config.getPluginName() + " " + config.getMode()).toList();
    }

    /**
     * 站点 1 保存的规则,按顺序,每条为“编号 路径 类型”。
     */
    private List<String> rules() {
        return gateway.database.rulesOf(1).stream().map(row -> row.id + " " + row.path + " " + row.type).toList();
    }

    // ---------- 新建站点 ----------

    /**
     * 设计文档的例子:新建站点时限制来源,/private/ 要求访问密钥。第一份配置就带着保护,只下发一次。
     */
    @Test
    void initialPluginsArePublishedWithTheSite() {
        int loads = gateway.proxy.loads();

        SiteResult created = gateway.siteService.create(alice, protectedSite(
                Map.of("ip-restriction", override(Map.of("allow", List.of("203.0.113.0/24")))),
                Map.of("key-auth", KEY_AUTH)).build());

        assertThat(created.getId()).isEqualTo(2);
        assertThat(created.getIpAllow()).as("旧字段显示本层的覆盖").containsExactly("203.0.113.0/24");
        assertThat(created.getRules()).singleElement().satisfies(rule -> {
            assertThat(rule.getRuleId()).isEqualTo(4);
            assertThat(rule.getRequireKey()).isTrue();
        });
        assertThat(settings()).containsExactly("站点 2 ip-restriction OVERRIDE", "站点 2 的规则 4 key-auth OVERRIDE");
        assertThat(gateway.proxy.loads()).as("站点和它的插件一次下发,新路径没有不受保护的时候").isEqualTo(loads + 1);
        RulePlugins delivered = gateway.pluginsOf(4);
        assertThat(delivered.ipAccess().getAllow()).containsExactly("203.0.113.0/24");
        assertThat(delivered.requiresKey()).isTrue();
    }

    /**
     * initialPlugins 在站点保存之后才校验(要用数据库分配的编号),无效时站点也不能留下。
     */
    @Test
    void invalidInitialPluginsLeaveNoSiteBehind() {
        int loads = gateway.proxy.loads();
        Map<String, PluginCommand> nullEntry = new HashMap<>();
        nullEntry.put("key-auth", null);

        assertRejected(() -> gateway.siteService.create(alice, protectedSite(
                        Map.of("ip-restriction", override(Map.of("allows", List.of("203.0.113.0/24")))),
                        Map.of("key-auth", KEY_AUTH)).build()),
                Type.INVALID, ErrorCode.VALIDATION_FAILED).as("字段名写错")
                .satisfies(e -> assertThat(e.getDetails())
                        .isEqualTo(Map.of("plugin", "ip-restriction", "field", "allows")));
        // 插件接口里不存在的插件是 404,这里它是请求体的内容,所以是请求无效
        assertRejected(() -> gateway.siteService.create(alice, protectedSite(Map.of("acl", KEY_AUTH), null).build()),
                Type.INVALID, ErrorCode.VALIDATION_FAILED).withMessage("initialPlugins 里的插件不存在:acl")
                .satisfies(e -> assertThat(e.getDetails()).isEqualTo(Map.of("plugin", "acl")));
        assertRejected(() -> gateway.siteService.create(alice, protectedSite(null, nullEntry).build()),
                Type.INVALID, ErrorCode.VALIDATION_FAILED).withMessage("initialPlugins 里的 key-auth 不能为 null");
        assertRejected(() -> gateway.siteService.create(alice, protectedSite(
                        Map.of("rate-limiting", inherit()), null).build()),
                Type.INVALID, ErrorCode.VALIDATION_FAILED).as("没有列出的插件就是继承,不用写 INHERIT");
        assertRejected(() -> gateway.siteService.create(alice, protectedSite(
                        Map.of("rate-limiting", enforced(Map.of("second", 5))), null).build()),
                Type.INVALID, ErrorCode.VALIDATION_FAILED).as("站点上不能强制");
        assertRejected(() -> gateway.siteService.create(alice, site("private.example.com",
                        staticFiles("/").initialPlugins(Map.of("key-auth", KEY_AUTH))).build()),
                Type.INVALID, ErrorCode.VALIDATION_FAILED).withMessageContaining("不适用于 STATIC 规则");
        assertRejected(() -> gateway.siteService.create(alice, protectedSite(
                        null, Map.of("key-auth", KEY_AUTH)).ipDeny(List.of()).build()),
                Type.INVALID, ErrorCode.VALIDATION_FAILED).as("与旧字段混用,空的名单也算用了旧字段")
                .withMessageContaining("不能与 initialPlugins 或 preservePlugins 一起使用");

        assertThat(gateway.database.sites.size()).isEqualTo(1);
        assertThat(gateway.database.pluginConfigs.size()).isZero();
        assertThat(gateway.proxy.loads()).as("无效时不下发").isEqualTo(loads);
    }

    @Test
    void initialPluginsAreRolledBackWithTheSite() {
        gateway.proxy.mode = Mode.REJECT;

        assertThatThrownBy(() -> gateway.siteService.create(alice, protectedSite(
                Map.of("rate-limiting", override(Map.of("second", 5))), Map.of("key-auth", KEY_AUTH)).build()))
                .isInstanceOf(ProxyRejectedException.class);

        assertThat(gateway.database.sites.size()).isEqualTo(1);
        assertThat(gateway.database.pluginConfigs.size()).isZero();
    }

    // ---------- 修改站点:preservePlugins ----------

    @Test
    void preservePluginsKeepsSettingsAndAcceptsInitialPluginsOnNewRules() {
        put(SITE, "rate-limiting", override(Map.of("second", 50)));
        put(rule(1), "key-auth", KEY_AUTH);
        int loads = gateway.proxy.loads();

        SiteResult updated = gateway.siteService.update(alice, 1, preserving(proxied("/api/").ruleId(1L),
                proxied("/new/").initialPlugins(Map.of("key-auth", disabled()))).name("改名").build());

        assertThat(updated.getName()).isEqualTo("改名");
        assertThat(updated.getRules()).extracting(RuleResult::getRuleId, RuleResult::getRequireKey)
                .containsExactly(tuple(1L, true), tuple(4L, false));
        assertThat(gateway.proxy.loads()).as("新规则和它的插件一次下发").isEqualTo(loads + 1);
        assertThat(settings()).containsExactly("站点 1 rate-limiting OVERRIDE", "站点 1 的规则 1 key-auth OVERRIDE",
                "站点 1 的规则 4 key-auth DISABLED");
        assertThat(gateway.pluginsOf(1).requiresKey()).isTrue();
        assertThat(gateway.pluginsOf(4).requiresKey()).isFalse();
        assertThat(gateway.pluginsOf(4).rateLimit().getSecond()).as("新规则继承站点的限流").isEqualTo(50);

        assertRejected(() -> update(proxied("/api/").ruleId(1L)
                        .initialPlugins(Map.of("cors", override(Map.of("origins", List.of("*")))))),
                Type.INVALID, ErrorCode.VALIDATION_FAILED).as("已有的规则")
                .withMessageContaining("已经存在,不能使用 initialPlugins")
                .satisfies(e -> assertThat(e.getDetails()).isEqualTo(Map.of("ruleId", 1L, "index", 0)));
        assertRejected(() -> update(proxied("/api/").initialPlugins(Map.of("key-auth", disabled()))),
                Type.INVALID, ErrorCode.VALIDATION_FAILED).as("没有带编号、按路径对应上的也是已有的规则");
        assertRejected(() -> gateway.siteService.update(alice, 1, preserving(proxied("/api/").ruleId(1L),
                        proxied("/more/").initialPlugins(Map.of("key-auth", disabled())))
                        .preservePlugins(false).build()),
                Type.INVALID, ErrorCode.VALIDATION_FAILED).as("没有 preservePlugins")
                .withMessageContaining("要同时传 preservePlugins: true");
        assertRejected(() -> update(proxied("/api/").ruleId(1L).requireKey(true)),
                Type.INVALID, ErrorCode.VALIDATION_FAILED).as("与旧字段混用")
                .withMessageContaining("不能与 initialPlugins 或 preservePlugins 一起使用");
        assertRejected(() -> gateway.siteService.update(alice, 1, preserving(proxied("/api/").ruleId(1L))
                        .initialPlugins(Map.of("cors", override(Map.of("origins", List.of("*"))))).build()),
                Type.INVALID, ErrorCode.VALIDATION_FAILED).as("站点这一层")
                .withMessageContaining("已有的站点不能使用 initialPlugins");

        assertThat(rules()).containsExactly("1 /api/ PROXY", "4 /new/ PROXY");
        assertThat(settings()).hasSize(3);
        assertThat(gateway.proxy.loads()).isEqualTo(loads + 1);
    }

    /**
     * 忘了带 ruleId 就改路径时,规则会变成新规则,原来的访问密钥随旧规则删除,新路径直接公开。
     * 所以不保存,要求调用方说明是改路径还是新规则。
     */
    @Test
    void renamingAProtectedRuleWithoutItsIdIsRejected() {
        put(rule(1), "key-auth", KEY_AUTH);
        String before = gateway.proxy.loadedText();
        int loads = gateway.proxy.loads();

        assertRejected(() -> update(proxied("/v2/"), proxied("/orders/")), Type.CONFLICT, ErrorCode.CONFLICT)
                .withMessageContaining("规则 1(/api/) 会连同它的插件设置一起删除,同时新增了 /v2/")
                .satisfies(e -> assertThat(e.getDetails())
                        .isEqualTo(Map.of("removedRuleIds", List.of(1L), "newPaths", List.of("/v2/"))));

        assertThat(gateway.proxy.loads()).isEqualTo(loads);
        assertThat(gateway.proxy.loadedText()).isEqualTo(before);
        assertThat(rules()).containsExactly("1 /api/ PROXY", "2 /orders/ PROXY", "3 /public/ STATIC");

        update(proxied("/v2/").ruleId(1L), proxied("/orders/"));
        assertThat(rules()).as("带上编号").containsExactly("1 /v2/ PROXY", "2 /orders/ PROXY");
        assertThat(gateway.pluginsOf(1).requiresKey()).as("改了路径,访问密钥还在").isTrue();

        update(proxied("/v3/").initialPlugins(Map.of()), proxied("/orders/"));
        assertThat(rules()).as("说明是没有插件的新规则").containsExactly("4 /v3/ PROXY", "2 /orders/ PROXY");
        assertThat(gateway.pluginsOf(4).requiresKey()).isFalse();
        assertThat(settings()).isEmpty();
    }

    /**
     * 只删除规则,或者删除的规则没有自己的插件时,不会丢失保护,不需要说明。
     */
    @Test
    void removingRulesOrReplacingUnprotectedOnesIsAllowed() {
        put(rule(1), "key-auth", KEY_AUTH);
        put(SITE, "rate-limiting", override(Map.of("second", 50)));

        update(proxied("/api/"), proxied("/new/"));
        assertThat(rules()).as("被替换的规则 2 和 3 没有自己的插件,站点的设置不算").containsExactly("1 /api/ PROXY", "4 /new/ PROXY");
        assertThat(settings()).containsExactly("站点 1 的规则 1 key-auth OVERRIDE", "站点 1 rate-limiting OVERRIDE");

        update(proxied("/new/"));
        assertThat(rules()).as("只删除规则").containsExactly("4 /new/ PROXY");
        assertThat(settings()).as("规则的设置随规则删除").containsExactly("站点 1 rate-limiting OVERRIDE");
    }

    /**
     * 访问密钥不适用于 STATIC 规则,要先删除这项设置才能修改类型。
     */
    @Test
    void ruleCanBecomeStaticOnlyAfterRemovingKeyAuth() {
        put(rule(1), "key-auth", KEY_AUTH);
        int loads = gateway.proxy.loads();

        assertRejected(() -> update(staticFiles("/api/").ruleId(1L)), Type.CONFLICT, ErrorCode.CONFLICT)
                .withMessageContaining("规则 1 改为 STATIC 后,它的插件 key-auth 不再适用")
                .satisfies(e -> assertThat(e.getDetails()).isEqualTo(Map.of("ruleId", 1L, "plugin", "key-auth")));
        assertThat(rules()).as("规则已经在事务里改过,要回滚")
                .containsExactly("1 /api/ PROXY", "2 /orders/ PROXY", "3 /public/ STATIC");
        assertThat(gateway.proxy.loads()).isEqualTo(loads);

        gateway.pluginService.delete(alice, rule(1), "key-auth");
        put(SITE, "key-auth", KEY_AUTH);

        SiteResult updated = update(staticFiles("/api/").ruleId(1L));
        assertThat(updated.getRules()).singleElement()
                .satisfies(rule -> assertThat(rule.getType()).isEqualTo(SiteRuleType.STATIC));
        assertThat(gateway.pluginsOf(1).requiresKey()).as("站点上的访问密钥对 STATIC 规则不起作用,不妨碍修改类型").isFalse();
    }

    // ---------- 旧的访问控制字段 ----------

    /**
     * 旧的调用方按原来的全量语义保存三项访问控制:空值表示恢复继承,已有的禁用不变,其他插件不受影响。
     * 返回的旧字段只是本层的覆盖,原样提交回来不会把继承变成覆盖。
     */
    @Test
    void legacyFieldsOnlyTouchTheirOwnOverrides() {
        put(rule(1), "rate-limiting", disabled());
        put(rule(1), "cors", override(Map.of("origins", List.of("*"))));
        put(SITE, "key-auth", KEY_AUTH);
        put(rule(2), "rate-limiting", override(Map.of("minute", 60)));

        SiteResult echoed = gateway.siteService.get(1);
        assertThat(echoed.getRules().get(0).getRequireKey()).as("继承来的鉴权不显示").isFalse();
        assertThat(echoed.getRules().get(0).getRateLimit()).as("禁用不是覆盖").isNull();
        assertThat(echoed.getRules().get(1).getRateLimit().getMinute()).isEqualTo(60);
        assertThat(echoed.getIpAllow()).isEmpty();

        SiteResult updated = gateway.siteService.update(alice, 1, site("api.example.com",
                proxied("/api/").requireKey(false), proxied("/orders/"), staticFiles("/public/")).name("订单")
                .ipDeny(List.of("192.0.2.1")).build());

        assertThat(updated.getIpAllow()).isEmpty();
        assertThat(updated.getIpDeny()).containsExactly("192.0.2.1");
        assertThat(updated.getRules()).extracting(RuleResult::getRequireKey).containsExactly(false, false, null);
        assertThat(updated.getRules()).extracting(RuleResult::getRateLimit).as("规则 2 没有传限流,覆盖被删除")
                .containsOnlyNulls();
        assertThat(settings()).containsExactly("站点 1 的规则 1 rate-limiting DISABLED", "站点 1 的规则 1 cors OVERRIDE",
                "站点 1 key-auth OVERRIDE", "站点 1 ip-restriction OVERRIDE");
        assertThat(gateway.plugins.findAll()).filteredOn(config -> config.getMode() == PluginMode.OVERRIDE)
                .extracting(config -> config.getConfig().toMap())
                .containsExactly(Map.of("origins", List.of("*")), Map.of(), Map.of("deny", List.of("192.0.2.1")));
        RulePlugins delivered = gateway.pluginsOf(1);
        assertThat(delivered.requiresKey()).as("requireKey: false 不会禁用继承来的访问密钥").isTrue();
        assertThat(delivered.rateLimit()).isNull();
        assertThat(delivered.cors()).isNotNull();
        assertThat(delivered.ipAccess().getDeny()).containsExactly("192.0.2.1");
    }

    /**
     * 列表里的旧字段与单个查询相同:普通用户只读取自己站点的插件设置,管理员读取全部。
     */
    @Test
    void listShowsTheSameLegacyFieldsAsDetails() {
        CurrentUser bob = gateway.createUser("bob");
        gateway.siteService.create(bob, site("bob.example.com", proxied("/")).build());
        put(SITE, "ip-restriction", override(Map.of("deny", List.of("192.0.2.1"))));
        put(rule(2), "key-auth", KEY_AUTH);
        gateway.pluginService.put(bob, PluginLocation.site(2), "ip-restriction",
                override(Map.of("allow", List.of("10.0.0.0/8"))));
        gateway.pluginService.put(gateway.admin, PluginLocation.global(), "rate-limiting",
                override(Map.of("second", 100)));

        assertThat(gateway.siteService.list(alice, null)).singleElement()
                .usingRecursiveComparison().isEqualTo(gateway.siteService.get(1));
        assertThat(gateway.siteService.list(alice, null).getFirst().getIpDeny()).containsExactly("192.0.2.1");
        assertThat(gateway.siteService.list(alice, null).getFirst().getRules())
                .extracting(RuleResult::getRequireKey).containsExactly(false, true, null);
        assertThat(gateway.siteService.list(gateway.admin, null)).usingRecursiveComparison()
                .isEqualTo(List.of(gateway.siteService.get(1), gateway.siteService.get(2)));
        assertThat(gateway.siteService.list(gateway.admin, null).get(1).getIpAllow()).containsExactly("10.0.0.0/8");
    }
}
