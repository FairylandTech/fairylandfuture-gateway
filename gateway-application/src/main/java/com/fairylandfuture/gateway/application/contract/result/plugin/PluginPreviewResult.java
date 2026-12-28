package com.fairylandfuture.gateway.application.contract.result.plugin;

import com.fairylandfuture.gateway.common.enums.ChangeImpact;
import com.fairylandfuture.gateway.common.enums.RateLimitBy;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.util.List;

/**
 * 预览一次插件设置的变化。统计覆盖全部受影响的规则,changes 最多列出 20 条,放宽限制和需要核对的在前。
 */
@Getter
@AllArgsConstructor
public class PluginPreviewResult {

    public static final int MAX_CHANGES = 20;

    private final int affectedSiteCount;
    private final int affectedRuleCount;
    private final int relaxedRuleCount;
    private final int reviewRuleCount;
    private final boolean truncated;
    private final List<RuleChange> changes;

    /**
     * 一条规则的变化,只列出生效结果有变化的插件。
     */
    @Getter
    @AllArgsConstructor
    public static class RuleChange {

        private final long siteId;
        private final String siteName;
        private final long ruleId;
        private final String path;
        private final boolean relaxed;
        private final boolean review;
        private final List<PluginChange> plugins;
        private final RateLimitBy rateLimitByBefore;
        private final RateLimitBy rateLimitByAfter;
        private final Integer httpRedirectStatusBefore;
        private final Integer httpRedirectStatusAfter;
    }

    @Getter
    @AllArgsConstructor
    public static class PluginChange {

        private final String name;
        private final ChangeImpact impact;
        private final EffectivePluginResult before;
        private final EffectivePluginResult after;
    }
}
