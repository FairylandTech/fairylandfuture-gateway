package com.fairylandfuture.gateway.interfaces.rest.payload.site;

import com.fairylandfuture.gateway.application.contract.result.site.SiteResult.RuleResult;
import com.fairylandfuture.gateway.application.contract.result.site.SiteResult;
import com.fairylandfuture.gateway.common.enums.SiteRuleType;
import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.time.Instant;
import java.util.List;

/**
 * 站点。
 */
@Getter
@AllArgsConstructor
public class SiteResponse {

    @Schema(description = "编号")
    private final long id;
    @Schema(description = "名称")
    private final String name;
    @Schema(description = "所有者的用户名")
    private final String owner;
    @Schema(description = "域名,国际化域名显示为 punycode")
    private final List<String> domains;
    @Schema(description = "有证书后是否把 HTTP 跳转到 HTTPS")
    private final boolean forceHttps;
    @Schema(description = "旧字段:站点这一层的 IP 白名单覆盖。继承来的和禁用的显示为空,最终结果见插件接口")
    private final List<String> ipAllow;
    @Schema(description = "旧字段:站点这一层的 IP 黑名单覆盖。继承来的和禁用的显示为空")
    private final List<String> ipDeny;
    @Schema(description = "转发规则")
    private final List<RuleResponse> rules;
    @Schema(description = "正在使用的静态文件版本,没有发布过时为 null")
    private final Integer currentRelease;
    @Schema(description = "调用方自己的标识,没有设置时为 null")
    private final String externalRef;
    @Schema(description = "创建时间")
    private final Instant createdAt;
    @Schema(description = "修改时间,只切换发布版本时不变")
    private final Instant updatedAt;

    public static SiteResponse of(SiteResult site) {
        return new SiteResponse(site.getId(), site.getName(), site.getOwner(), site.getDomains(), site.isForceHttps(),
                site.getIpAllow(), site.getIpDeny(),
                site.getRules().stream().map(RuleResponse::of).toList(), site.getCurrentRelease(),
                site.getExternalRef(), site.getCreatedAt(), site.getUpdatedAt());
    }

    /**
     * 不适用于该类型的字段为 null,不会出现在响应里。
     */
    @Getter
    @AllArgsConstructor
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class RuleResponse {

        @Schema(description = "规则的编号。修改路径、调整顺序时不变,修改站点时用它对应这条规则")
        private final long ruleId;
        @Schema(description = "匹配的路径前缀")
        private final String path;
        @Schema(description = "PROXY 转发到后端,STATIC 提供已发布的静态文件")
        private final SiteRuleType type;
        @Schema(description = "后端的名称,只用于 PROXY")
        private final String upstream;
        @Schema(description = "是否支持 WebSocket,只用于 PROXY")
        private final Boolean websocket;
        @Schema(description = "找不到文件时是否返回 index.html,只用于 STATIC")
        private final Boolean spaFallback;
        @Schema(description = "旧字段:规则这一层是否覆盖为需要访问密钥,只用于 PROXY。继承来的显示为 false")
        private final Boolean requireKey;
        @Schema(description = "旧字段:规则这一层的限流覆盖,没有覆盖时不返回")
        private final RateLimitPayload rateLimit;
        @Schema(description = "等待后端返回数据的最长秒数,没有设置时不返回")
        private final Integer readTimeout;
        @Schema(description = "查找文件前是否先去掉 path,只用于 STATIC。path 为 / 时没有区别")
        private final Boolean stripPrefix;

        static RuleResponse of(RuleResult rule) {
            return new RuleResponse(rule.getRuleId(), rule.getPath(), rule.getType(), rule.getUpstream(),
                    rule.getWebsocket(), rule.getSpaFallback(), rule.getRequireKey(),
                    RateLimitPayload.of(rule.getRateLimit()), rule.getReadTimeout(), rule.getStripPrefix());
        }
    }
}
