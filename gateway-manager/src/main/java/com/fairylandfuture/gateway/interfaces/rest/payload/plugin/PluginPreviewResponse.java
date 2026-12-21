package com.fairylandfuture.gateway.interfaces.rest.payload.plugin;

import com.fairylandfuture.gateway.application.contract.result.plugin.PluginPreviewResult;
import com.fairylandfuture.gateway.common.enums.ChangeImpact;
import com.fairylandfuture.gateway.common.enums.RateLimitBy;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.util.List;

/**
 * 变更预览。统计覆盖全部受影响的规则,changes 最多列出 20 条。
 */
@Getter
@AllArgsConstructor
public class PluginPreviewResponse {

    @Schema(description = "生效结果有变化的站点数")
    private final int affectedSiteCount;
    @Schema(description = "生效结果有变化的规则数")
    private final int affectedRuleCount;
    @Schema(description = "限制被放宽的规则数,例如关闭鉴权、提高限额、移除黑名单地址、允许新的跨域来源")
    private final int relaxedRuleCount;
    @Schema(description = "无法自动判断是否放宽、需要人工核对的规则数,例如替换了白名单里的网段")
    private final int reviewRuleCount;
    @Schema(description = "changes 是否没有列全")
    private final boolean truncated;
    @Schema(description = "规则的变化,最多 20 条,放宽限制和需要核对的在前")
    private final List<RuleChangeResponse> changes;

    public static PluginPreviewResponse of(PluginPreviewResult result) {
        return new PluginPreviewResponse(result.getAffectedSiteCount(), result.getAffectedRuleCount(),
                result.getRelaxedRuleCount(), result.getReviewRuleCount(), result.isTruncated(),
                result.getChanges().stream().map(RuleChangeResponse::of).toList());
    }

    @Getter
    @AllArgsConstructor
    public static class RuleChangeResponse {

        @Schema(description = "站点编号")
        private final long siteId;
        @Schema(description = "站点名称")
        private final String siteName;
        @Schema(description = "规则编号")
        private final long ruleId;
        @Schema(description = "规则的路径")
        private final String path;
        @Schema(description = "是否有限制被放宽")
        private final boolean relaxed;
        @Schema(description = "是否需要人工核对")
        private final boolean review;
        @Schema(description = "生效结果有变化的插件")
        private final List<PluginChangeResponse> plugins;
        @Schema(description = "变化前限流的计数方式,不限流时为 null")
        private final RateLimitBy rateLimitByBefore;
        @Schema(description = "变化后限流的计数方式,不限流时为 null")
        private final RateLimitBy rateLimitByAfter;
        @Schema(description = "变化前用 HTTP 访问已有证书的域名得到的状态码,不强制 HTTPS 时为 null")
        private final Integer httpRedirectStatusBefore;
        @Schema(description = "变化后用 HTTP 访问已有证书的域名得到的状态码,不强制 HTTPS 时为 null")
        private final Integer httpRedirectStatusAfter;

        static RuleChangeResponse of(PluginPreviewResult.RuleChange change) {
            return new RuleChangeResponse(change.getSiteId(), change.getSiteName(), change.getRuleId(),
                    change.getPath(), change.isRelaxed(), change.isReview(),
                    change.getPlugins().stream().map(PluginChangeResponse::of).toList(),
                    change.getRateLimitByBefore(), change.getRateLimitByAfter(), change.getHttpRedirectStatusBefore(),
                    change.getHttpRedirectStatusAfter());
        }
    }

    @Getter
    @AllArgsConstructor
    public static class PluginChangeResponse {

        @Schema(description = "插件名")
        private final String name;
        @Schema(description = "对访客的影响:RELAXED 放宽,REVIEW 需要核对,TIGHTENED 收紧,CHANGED 其他变化")
        private final ChangeImpact impact;
        @Schema(description = "变化前的生效结果")
        private final EffectivePluginResponse before;
        @Schema(description = "变化后的生效结果")
        private final EffectivePluginResponse after;

        static PluginChangeResponse of(PluginPreviewResult.PluginChange change) {
            return new PluginChangeResponse(change.getName(), change.getImpact(),
                    EffectivePluginResponse.of(change.getBefore()), EffectivePluginResponse.of(change.getAfter()));
        }
    }
}
