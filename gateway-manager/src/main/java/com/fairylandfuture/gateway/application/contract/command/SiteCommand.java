package com.fairylandfuture.gateway.application.contract.command;

import com.fairylandfuture.gateway.application.contract.shared.RateLimitSetting;
import com.fairylandfuture.gateway.common.enums.SiteRuleType;
import lombok.Builder;
import lombok.Getter;

import java.util.List;

/**
 * 新建或修改站点。
 */
@Getter
@Builder
public class SiteCommand {

    private final String name;
    private final List<String> domains;
    private final boolean forceHttps;
    /**
     * IP 黑白名单,为 null 表示不限制。
     */
    private final List<String> ipAllow;
    private final List<String> ipDeny;
    /**
     * 所有者的用户名。新建时为 null 表示调用方自己,修改时为 null 表示不变。
     */
    private final String owner;
    /**
     * 调用方自己的标识。修改时为 null 表示不变,空字符串表示取消。
     */
    private final String externalRef;
    private final List<RuleCommand> rules;

    /**
     * 没有传的字段为 null。
     */
    @Getter
    @Builder
    public static class RuleCommand {

        /**
         * 原有规则的编号,修改站点时用来对应原有的规则。
         */
        private final Long ruleId;
        private final String path;
        private final SiteRuleType type;
        private final String upstream;
        private final Boolean websocket;
        private final Boolean spaFallback;
        private final Boolean requireKey;
        private final RateLimitSetting rateLimit;
        private final Integer readTimeout;
        private final Boolean stripPrefix;
    }
}
