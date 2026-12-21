package com.fairylandfuture.gateway.interfaces.rest.payload.site;

import com.fairylandfuture.gateway.application.contract.command.SiteCommand;
import com.fairylandfuture.gateway.application.contract.command.SiteCommand.RuleCommand;
import com.fairylandfuture.gateway.common.enums.SiteRuleType;
import com.fairylandfuture.gateway.interfaces.rest.payload.plugin.PluginRequest;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;

import java.util.List;
import java.util.Map;

/**
 * forceHttps 不传时为 true。每个域名在证书签发后才开始跳转到 HTTPS。
 * ipAllow、ipDeny、requireKey、rateLimit 是 0.2.x 的访问控制字段,表示本层的覆盖;新的调用方用 initialPlugins、
 * preservePlugins 和插件接口,两种方式不能混用。
 * owner 是所有者的用户名,只有管理员可以指定其他人。新建时不传表示自己,修改时不传表示不变。
 */
@Getter
@Setter
@Schema(example = """
        {
          "name": "订单接口",
          "domains": ["api.example.com"],
          "forceHttps": true,
          "initialPlugins": {
            "ip-restriction": { "mode": "OVERRIDE", "config": { "deny": ["203.0.113.9"] } }
          },
          "rules": [
            {
              "path": "/",
              "type": "PROXY",
              "upstream": "order-api",
              "websocket": false,
              "initialPlugins": {
                "rate-limiting": { "mode": "OVERRIDE", "config": { "second": 10, "minute": 300 } }
              }
            }
          ]
        }""")
public class SiteRequest {

    @NotBlank
    @Size(max = 100)
    @Schema(description = "名称", example = "订单接口")
    private String name;
    @NotEmpty
    @Schema(description = "域名,不能被其他站点使用,不支持泛域名。一个站点默认最多 1000 个,部署时可以调整", example = "[\"api.example.com\"]")
    private List<String> domains;
    @Schema(description = "有证书后是否把 HTTP 跳转到 HTTPS,不传时为 true", example = "true")
    private Boolean forceHttps;
    @Size(max = 200)
    @Schema(description = "旧字段:站点的 IP 白名单覆盖,填写 IP 或网段。不为空时,只有名单里的 IP 可以访问。"
            + "修改时不传或为空表示恢复继承。新的调用方请用插件 ip-restriction", example = "[\"203.0.113.0/24\"]")
    private List<String> ipAllow;
    @Size(max = 200)
    @Schema(description = "旧字段:站点的 IP 黑名单覆盖,填写 IP 或网段。同时在白名单里时,仍然不能访问",
            example = "[\"203.0.113.9\"]")
    private List<String> ipDeny;
    @Schema(description = "修改站点时保留站点和原有规则的插件设置,只为新增的规则保存 initialPlugins。"
            + "新的管理页面修改站点时应传 true。为 true 时不能使用旧的访问控制字段")
    private Boolean preservePlugins;
    @Schema(description = "新建站点时站点上的插件,以插件名为键,值与插件接口的请求体相同,只接受 OVERRIDE 和 DISABLED。"
            + "没有列出的插件继承全局。与站点一起保存、一起下发。修改站点时不能使用")
    private Map<String, @Valid PluginRequest> initialPlugins;
    @Schema(description = "所有者的用户名,只有管理员可以指定其他人。新建时不传表示自己,修改时不传表示不变")
    private String owner;
    @Size(max = 100)
    @Schema(description = "调用方自己的标识,同一所有者内不能重复,重复时返回 409 和已有站点的编号。可以用它查询站点。"
            + "修改时不传表示不变,空字符串表示取消", example = "order-42")
    private String externalRef;
    @NotEmpty
    @Size(max = 50)
    @Schema(description = "转发规则,路径不能重复。修改站点时,带 ruleId 的规则按编号对应原有的规则,"
            + "不带的按完全相同的 path 对应,没有对应上的原有规则会被删除")
    private List<@NotNull @Valid RuleRequest> rules;

    public SiteCommand toCommand() {
        return SiteCommand.builder().name(name).domains(domains).forceHttps(forceHttps == null || forceHttps)
                .ipAllow(ipAllow).ipDeny(ipDeny).preservePlugins(Boolean.TRUE.equals(preservePlugins))
                .initialPlugins(PluginRequest.toCommands(initialPlugins)).owner(owner)
                .externalRef(externalRef).rules(rules.stream().map(RuleRequest::toCommand).toList()).build();
    }

    /**
     * upstream、websocket、requireKey 和 readTimeout 只用于 PROXY,spaFallback 和 stripPrefix 只用于 STATIC。rateLimit 不传时不限流。
     */
    @Getter
    @Setter
    public static class RuleRequest {

        @Schema(description = "规则的编号,只用于修改站点。填写后保留这条规则的编号,可以同时修改 path、调整顺序。"
                + "必须是本站点的规则,不能重复。不传时按 path 对应原有的规则,没有对应的作为新规则。新建站点时不能填写",
                example = "12")
        private Long ruleId;
        @NotNull
        @Schema(description = "匹配的路径前缀,按完整的路径段匹配:/auth 匹配 /auth 和 /auth/login,不匹配 /authorize。"
                + "PROXY 规则以 / 结尾时,只匹配它下面的路径。STATIC 规则写不写末尾的 / 结果相同,访问 /docs 时跳转到 /docs/",
                example = "/api/")
        private String path;
        @NotNull
        @Schema(description = "PROXY 转发到后端,STATIC 提供已发布的静态文件")
        private SiteRuleType type;
        @Schema(description = "后端的名称,只用于 PROXY,必须填写", example = "order-api")
        private String upstream;
        @Schema(description = "是否支持 WebSocket,只用于 PROXY")
        private Boolean websocket;
        @Schema(description = "找不到文件时是否返回 index.html(单页应用),只用于 STATIC")
        private Boolean spaFallback;
        @Schema(description = "查找文件前是否先去掉 path,只用于 STATIC。为 true 时,规则 /docs 下的 /docs/js/app.js 对应 zip 里的 "
                + "js/app.js;为 false 时对应 docs/js/app.js。新规则不传时为 true,修改原有的规则时不传表示不变")
        private Boolean stripPrefix;
        @Schema(description = "旧字段:规则的访问密钥覆盖,访问时必须用请求头 X-API-Key 带上站点的访问密钥,只用于 PROXY。"
                + "新的调用方请用插件 key-auth")
        private Boolean requireKey;
        @Valid
        @Schema(description = "旧字段:规则的限流覆盖,不传时恢复继承。需要访问密钥时按密钥计数,否则按访客 IP 计数。"
                + "新的调用方请用插件 rate-limiting")
        private RateLimitPayload rateLimit;
        @Schema(description = "等待后端返回数据的最长秒数,1 到 3600,只用于 PROXY。不传时为 60,websocket 为 true 时为 3600。"
                + "设置后,请求失败时不会自动重试", example = "360")
        private Integer readTimeout;
        @Schema(description = "新规则上的插件,以插件名为键,值与插件接口的请求体相同。新建站点时可以使用;"
                + "修改站点时要同时传 preservePlugins: true,并且只能用在对应后确定为新增的规则上。"
                + "同一次修改会删除有插件的规则时,新增的规则必须填写,没有插件时填写 {},否则返回 409")
        private Map<String, @Valid PluginRequest> initialPlugins;

        private RuleCommand toCommand() {
            return RuleCommand.builder().ruleId(ruleId).path(path).type(type).upstream(upstream).websocket(websocket)
                    .spaFallback(spaFallback).requireKey(requireKey)
                    .rateLimit(rateLimit == null ? null : rateLimit.toSetting()).readTimeout(readTimeout)
                    .stripPrefix(stripPrefix).initialPlugins(PluginRequest.toCommands(initialPlugins)).build();
        }
    }
}
