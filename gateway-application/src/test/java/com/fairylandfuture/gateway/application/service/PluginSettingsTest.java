package com.fairylandfuture.gateway.application.service;

import com.fairylandfuture.gateway.application.contract.command.PluginCommand;
import com.fairylandfuture.gateway.application.contract.shared.CurrentUser;
import com.fairylandfuture.gateway.application.testkit.GatewayFixture;
import com.fairylandfuture.gateway.common.enums.ErrorCode;
import com.fairylandfuture.gateway.common.enums.PluginMode;
import com.fairylandfuture.gateway.common.enums.PluginScope;
import com.fairylandfuture.gateway.common.enums.SiteRuleType;
import com.fairylandfuture.gateway.common.exception.DomainException.Type;
import com.fairylandfuture.gateway.domain.model.plugin.PluginConfigDomain;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.KeyAuthConfig;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.PluginCatalog;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.PluginDefinition;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.PluginTarget;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.RateLimit;
import com.fairylandfuture.gateway.domain.model.site.valueobject.RulePath;
import com.fairylandfuture.gateway.domain.model.site.valueobject.SiteRule;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.fairylandfuture.gateway.application.testkit.Commands.disabled;
import static com.fairylandfuture.gateway.application.testkit.Commands.enforced;
import static com.fairylandfuture.gateway.application.testkit.Commands.override;
import static com.fairylandfuture.gateway.application.testkit.Commands.proxy;
import static com.fairylandfuture.gateway.application.testkit.Commands.site;
import static com.fairylandfuture.gateway.application.testkit.Commands.staticFiles;
import static com.fairylandfuture.gateway.application.testkit.DomainAssertions.assertRejected;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * 站点接口和插件接口共用的校验和保存,直接调用。它们怎样用在用例里,见 PluginServiceTest 和 PluginSiteTest。
 */
class PluginSettingsTest {

    private static final PluginDefinition RATE_LIMITING = PluginCatalog.get("rate-limiting");
    private static final PluginTarget SITE = PluginTarget.site(1);
    private static final PluginTarget RULE = PluginTarget.rule(1, 1);

    private final GatewayFixture gateway = new GatewayFixture();
    private final PluginSettings settings = new PluginSettings(gateway.plugins);

    private CurrentUser alice;

    private static SiteRule asStatic(long ruleId) {
        return SiteRule.staticFiles(RulePath.parse("/files/"), false).withId(ruleId);
    }

    /**
     * 站点 1 属于 alice,规则 1 和 2 都是 PROXY。
     */
    @BeforeEach
    void createSite() {
        gateway.createUpstream("web", "web:80");
        alice = gateway.createUser("alice");
        gateway.siteService.create(alice, site("api.example.com", proxy("/api/", "web"), proxy("/orders/", "web"))
                .build());
    }

    /**
     * 保存的全部插件设置,按保存的顺序,每条为“位置 插件 模式 配置”。
     */
    private List<String> saved() {
        return gateway.plugins.findAll().stream()
                .map(config -> config.getTarget() + " " + config.getPluginName() + " " + config.getMode() + " "
                        + (config.getConfig() == null ? null : config.getConfig().toMap())).toList();
    }

    private void disable(PluginTarget target, String name) {
        gateway.plugins.save(PluginConfigDomain.builder().pluginName(name).target(target).mode(PluginMode.DISABLED)
                .build());
    }

    @Test
    void onlyAdminsEditGlobalSettings() {
        assertRejected(() -> PluginSettings.checkEditable(alice, RATE_LIMITING, PluginScope.GLOBAL),
                Type.FORBIDDEN, ErrorCode.FORBIDDEN).withMessage("只有管理员可以设置全局的插件");
        assertThatCode(() -> {
            PluginSettings.checkEditable(alice, RATE_LIMITING, PluginScope.SITE);
            PluginSettings.checkEditable(alice, RATE_LIMITING, PluginScope.RULE);
            PluginSettings.checkEditable(gateway.admin, RATE_LIMITING, PluginScope.GLOBAL);
        }).doesNotThrowAnyException();
    }

    /**
     * 先检查权限:没有权限的调用方不应该先得到“配置无效”,改好了再被告知不能设置。
     */
    @Test
    void permissionIsCheckedBeforeTheContent() {
        assertRejected(() -> PluginSettings.configure(alice, RATE_LIMITING, PluginTarget.global(), null,
                override(Map.of("second", 0))), Type.FORBIDDEN, ErrorCode.FORBIDDEN);
        assertRejected(() -> PluginSettings.configure(gateway.admin, RATE_LIMITING, PluginTarget.global(), null,
                override(Map.of("second", 0))), Type.INVALID, ErrorCode.VALIDATION_FAILED);
    }

    /**
     * 只校验和转换,不保存:预览也用它。
     */
    @Test
    void configureBuildsTheSettingWithoutSavingIt() {
        PluginConfigDomain global = PluginSettings.configure(gateway.admin, RATE_LIMITING, PluginTarget.global(),
                null, enforced(Map.of("second", 100.0)));
        PluginConfigDomain onRule = PluginSettings.configure(alice, PluginCatalog.get("key-auth"), RULE,
                SiteRuleType.PROXY, disabled());

        assertThat(global.getId()).isNull();
        assertThat(global.getTarget()).isEqualTo(PluginTarget.global());
        assertThat(global.getMode()).isEqualTo(PluginMode.OVERRIDE);
        assertThat(global.isEnforced()).isTrue();
        assertThat(global.getConfig().toMap()).isEqualTo(Map.of("second", 100));
        assertThat(onRule.getTarget()).isEqualTo(RULE);
        assertThat(onRule.getMode()).isEqualTo(PluginMode.DISABLED);
        assertThat(onRule.getConfig()).isNull();
        assertRejected(() -> PluginSettings.configure(alice, PluginCatalog.get("key-auth"), RULE,
                SiteRuleType.STATIC, override(Map.of())), Type.INVALID, ErrorCode.VALIDATION_FAILED)
                .as("规则的类型交给了领域层").withMessageContaining("不适用于 STATIC 规则");
        assertThat(saved()).isEmpty();
    }

    @Test
    void saveInitialSavesEveryListedPlugin() {
        Map<String, PluginCommand> initial = new LinkedHashMap<>();
        initial.put("rate-limiting", override(Map.of("minute", 60)));
        initial.put("key-auth", disabled());

        settings.saveInitial(alice, RULE, SiteRuleType.PROXY, null);
        settings.saveInitial(alice, RULE, SiteRuleType.PROXY, Map.of());
        assertThat(saved()).as("没有传和空的都表示全部继承").isEmpty();

        settings.saveInitial(alice, RULE, SiteRuleType.PROXY, initial);

        assertThat(saved()).containsExactly("站点 1 的规则 1 rate-limiting OVERRIDE {minute=60}",
                "站点 1 的规则 1 key-auth DISABLED null");
    }

    @Test
    void saveInitialRejectsUnknownAndEmptyEntries() {
        Map<String, PluginCommand> nullEntry = new HashMap<>();
        nullEntry.put("cors", null);

        assertRejected(() -> settings.saveInitial(alice, SITE, null, Map.of("acl", override(Map.of()))),
                Type.INVALID, ErrorCode.VALIDATION_FAILED).withMessage("initialPlugins 里的插件不存在:acl")
                .satisfies(e -> assertThat(e.getDetails()).isEqualTo(Map.of("plugin", "acl")));
        assertRejected(() -> settings.saveInitial(alice, SITE, null, nullEntry),
                Type.INVALID, ErrorCode.VALIDATION_FAILED).withMessage("initialPlugins 里的 cors 不能为 null")
                .satisfies(e -> assertThat(e.getDetails()).isEqualTo(Map.of("plugin", "cors")));
        assertRejected(() -> settings.saveInitial(alice, PluginTarget.global(), null,
                Map.of("rate-limiting", override(Map.of("second", 5)))), Type.FORBIDDEN, ErrorCode.FORBIDDEN);
        assertThat(saved()).isEmpty();
    }

    /**
     * 0.2.x 的字段只表示本层的覆盖:有值时保存为覆盖;没有值时删除本层的覆盖,已有的禁用保持不变。
     */
    @Test
    void replaceLegacyOnlyRemovesOverrides() {
        disable(RULE, "key-auth");
        gateway.plugins.save(PluginSettings.configure(alice, RATE_LIMITING, RULE, SiteRuleType.PROXY,
                override(Map.of("second", 5))));

        settings.replaceLegacy(RULE, KeyAuthConfig.NAME, null);
        settings.replaceLegacy(RULE, RateLimit.NAME, null);
        settings.replaceLegacy(SITE, RateLimit.NAME, null);
        assertThat(saved()).as("禁用保留,覆盖删除,本来没有的不变")
                .containsExactly("站点 1 的规则 1 key-auth DISABLED null");

        settings.replaceLegacy(RULE, KeyAuthConfig.NAME, KeyAuthConfig.INSTANCE);
        settings.replaceLegacy(RULE, RateLimit.NAME, RateLimit.parse(null, 60, null));
        assertThat(saved()).as("旧的调用方明确要求时,禁用改为覆盖")
                .containsExactly("站点 1 的规则 1 key-auth OVERRIDE {}",
                        "站点 1 的规则 1 rate-limiting OVERRIDE {minute=60}");
    }

    /**
     * 规则改了类型后,只有规则自己的设置必须仍然适用。站点上的设置对不适用的规则本来就不起作用。
     */
    @Test
    void checkApplicableLooksOnlyAtTheRuleItself() {
        gateway.plugins.save(PluginSettings.configure(alice, PluginCatalog.get("key-auth"), SITE, null,
                override(Map.of())));
        gateway.plugins.save(PluginSettings.configure(alice, RATE_LIMITING, RULE, SiteRuleType.PROXY,
                override(Map.of("second", 5))));
        disable(PluginTarget.rule(1, 2), "key-auth");

        assertThatCode(() -> settings.checkApplicable(1, asStatic(1))).as("限流适用于 STATIC 规则")
                .doesNotThrowAnyException();
        assertRejected(() -> settings.checkApplicable(1, asStatic(2)), Type.CONFLICT, ErrorCode.CONFLICT)
                .as("禁用也是规则自己的设置")
                .withMessage("规则 2 改为 STATIC 后,它的插件 key-auth 不再适用,请先删除规则上的这项设置")
                .satisfies(e -> assertThat(e.getDetails()).isEqualTo(Map.of("ruleId", 2L, "plugin", "key-auth")));
    }
}
