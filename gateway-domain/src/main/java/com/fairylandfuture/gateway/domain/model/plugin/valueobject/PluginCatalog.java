package com.fairylandfuture.gateway.domain.model.plugin.valueobject;

import com.fairylandfuture.gateway.common.enums.ErrorCode;
import com.fairylandfuture.gateway.common.enums.PluginScope;
import com.fairylandfuture.gateway.common.enums.SiteRuleType;
import com.fairylandfuture.gateway.common.exception.DomainException;

import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 可以使用的全部插件,顺序固定。不开放 Kong 自带的其他插件。
 */
public final class PluginCatalog {

    private static final EnumSet<PluginScope> ALL_SCOPES = EnumSet.allOf(PluginScope.class);
    private static final EnumSet<SiteRuleType> ALL_RULES = EnumSet.allOf(SiteRuleType.class);

    private static final List<PluginDefinition> ALL = List.of(ipRestriction(), keyAuth(), rateLimiting(), cors(),
            requestSize());

    private PluginCatalog() {
    }

    public static List<PluginDefinition> all() {
        return ALL;
    }

    public static Optional<PluginDefinition> find(String name) {
        return ALL.stream().filter(definition -> definition.getName().equals(name)).findFirst();
    }

    public static PluginDefinition get(String name) {
        return find(name).orElseThrow(() -> new IllegalArgumentException("没有这个插件:" + name));
    }

    private static PluginDefinition ipRestriction() {
        return PluginDefinition.builder()
                .name(IpRestrictionConfig.NAME)
                .title("IP 黑白名单")
                .description("allow 不为空时,只有名单里的 IP 可以访问;同时在两个名单里的 IP 不能访问。"
                        + "allow 取最近一层填写的,deny 把全局、站点、规则的名单合并。全局只能设置 deny")
                .scopes(ALL_SCOPES).ruleTypes(ALL_RULES).ownerEditable(true)
                .fields(List.of(
                        PluginField.strings("allow", "白名单,IP 或网段。不填写时沿用上级的白名单,填写 [] 清除上级的白名单",
                                false, IpRestrictionConfig.MAX_ITEMS),
                        PluginField.strings("deny", "黑名单,IP 或网段,追加到上级的黑名单后面", false,
                                IpRestrictionConfig.MAX_ITEMS)))
                .parser((scope, input) -> {
                    IpRestrictionConfig config = IpRestrictionConfig.parse(input);
                    if (scope == PluginScope.GLOBAL && (config.hasAllow() || config.denyOrEmpty().isEmpty())) {
                        throw DomainException.invalid(ErrorCode.VALIDATION_FAILED, "全局的 ip-restriction 只能设置不为空的 deny",
                                Map.of("plugin", IpRestrictionConfig.NAME, "field", config.hasAllow() ? "allow" : "deny"));
                    }
                    return config;
                })
                .build();
    }

    private static PluginDefinition keyAuth() {
        return PluginDefinition.builder()
                .name(KeyAuthConfig.NAME)
                .title("访问密钥")
                .description("访问时必须用请求头 X-API-Key 带上站点的访问密钥,只接受本站点的密钥。"
                        + "只能设置在站点和规则上:全局启用会让还没有密钥的站点全部返回 401")
                .scopes(EnumSet.of(PluginScope.SITE, PluginScope.RULE))
                .ruleTypes(EnumSet.of(SiteRuleType.PROXY)).ownerEditable(true)
                .fields(List.of())
                .parser((scope, input) -> KeyAuthConfig.parse(input))
                .build();
    }

    private static PluginDefinition rateLimiting() {
        return PluginDefinition.builder()
                .name(RateLimit.NAME)
                .title("限流")
                .description("每条规则单独计数,同一条规则的多个域名共用计数。需要访问密钥的规则按密钥计数,其他规则按访客 IP 计数。"
                        + "计数保存在 Kong 的内存里,重启 Kong 后清零")
                .scopes(ALL_SCOPES).ruleTypes(ALL_RULES).ownerEditable(true)
                .fields(List.of(
                        PluginField.integer("second", "每秒最多的请求数", false, 1, Integer.MAX_VALUE, null),
                        PluginField.integer("minute", "每分钟最多的请求数,不能小于 second", false, 1, Integer.MAX_VALUE,
                                null),
                        PluginField.integer("hour", "每小时最多的请求数,不能小于 second 和 minute", false, 1,
                                Integer.MAX_VALUE, null)))
                .parser((scope, input) -> RateLimit.parse(input))
                .build();
    }

    private static PluginDefinition cors() {
        return PluginDefinition.builder()
                .name(CorsConfig.NAME)
                .title("跨域访问(CORS)")
                .description("允许指定来源的网页跨域访问。预检请求由网关直接应答,不转给后端,也不检查访问密钥;"
                        + "不在 IP 白名单里的访客发出的预检请求同样会得到应答,之后的实际请求仍被拒绝")
                .scopes(ALL_SCOPES).ruleTypes(ALL_RULES).ownerEditable(true)
                .fields(List.of(
                        PluginField.strings("origins", "允许的来源,如 https://app.example.com。允许全部来源时只填写 *",
                                true, CorsConfig.MAX_ITEMS),
                        PluginField.choices("methods", "允许的方法,不填写时允许全部方法", CorsConfig.METHODS,
                                CorsConfig.METHODS),
                        PluginField.strings("headers", "允许的请求头,不填写时允许预检请求里列出的全部请求头", false,
                                CorsConfig.MAX_ITEMS),
                        PluginField.strings("exposedHeaders", "允许网页读取的响应头", false, CorsConfig.MAX_ITEMS),
                        PluginField.bool("credentials", "是否允许带上 cookie 等凭据。为 true 时 origins 不能是 *", false),
                        PluginField.integer("maxAge", "浏览器缓存预检结果的秒数", false, 0, CorsConfig.MAX_AGE, null)))
                .parser((scope, input) -> CorsConfig.parse(input))
                .build();
    }

    private static PluginDefinition requestSize() {
        return PluginDefinition.builder()
                .name(RequestSizeConfig.NAME)
                .title("请求大小限制")
                .description("请求体超过上限时返回 413。最大 1024 MB,不影响管理 API 上传 zip")
                .scopes(ALL_SCOPES).ruleTypes(ALL_RULES).ownerEditable(true)
                .fields(List.of(
                        PluginField.integer("allowedPayloadSize", "请求体的大小上限", true, 1, RequestSizeConfig.MAX_BYTES,
                                128),
                        PluginField.choice("sizeUnit", "allowedPayloadSize 的单位", RequestSizeConfig.UNITS,
                                RequestSizeConfig.DEFAULT_UNIT)))
                .parser((scope, input) -> RequestSizeConfig.parse(input))
                .build();
    }
}
