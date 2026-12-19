package com.fairylandfuture.gateway.domain.model.site.valueobject;

import com.fairylandfuture.gateway.common.enums.SiteRuleType;
import com.fairylandfuture.gateway.common.exception.DomainException;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.With;

/**
 * 站点的一条转发规则。upstreamId、upstreamName、websocket、requireKey、readTimeout 只用于 PROXY,
 * spaFallback 和 stripPrefix 只用于 STATIC。
 * 规则的编号保存后不变:改路径、调整顺序都保留原来的编号,Kong 的服务名和以后的插件配置都按编号对应。
 */
@Getter
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public final class SiteRule {

    private static final int MAX_READ_TIMEOUT = 3600;

    /**
     * 编号,保存之前为 null。修改站点时为对应的原有规则的编号,没有对应的为 null,保存时分配新的编号。
     */
    @With
    private final Long id;
    private final RulePath path;
    private final SiteRuleType type;
    private final Long upstreamId;
    private final String upstreamName;
    private final boolean websocket;
    private final boolean spaFallback;
    /**
     * 访问时是否必须带上站点的访问密钥。
     */
    @With
    private final boolean requireKey;
    /**
     * 不限流时为 null。
     */
    @With
    private final RateLimit rateLimit;
    /**
     * 等待后端返回数据的最长秒数,没有设置时为 null。
     */
    private final Integer readTimeout;
    /**
     * 查找文件前是否先去掉 path。为 true 时,/docs/a.js 对应 zip 里的 a.js,否则对应 docs/a.js。
     * 0.2.1 及以前的规则都是 false。
     */
    @With
    private final boolean stripPrefix;

    public static SiteRule proxy(RulePath path, long upstreamId, String upstreamName, boolean websocket) {
        return new SiteRule(null, path, SiteRuleType.PROXY, upstreamId, upstreamName, websocket, false, false, null,
                null, false);
    }

    public static SiteRule staticFiles(RulePath path, boolean spaFallback) {
        return new SiteRule(null, path, SiteRuleType.STATIC, null, null, false, spaFallback, false, null, null, true);
    }

    public SiteRule withReadTimeout(Integer seconds) {
        if (seconds != null && (seconds < 1 || seconds > MAX_READ_TIMEOUT)) {
            throw DomainException.invalid("readTimeout 应为 1 到 " + MAX_READ_TIMEOUT + " 秒:" + path);
        }
        return new SiteRule(id, path, type, upstreamId, upstreamName, websocket, spaFallback, requireKey, rateLimit,
                seconds, stripPrefix);
    }
}
