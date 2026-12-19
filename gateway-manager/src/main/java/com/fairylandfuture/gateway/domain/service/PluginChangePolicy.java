package com.fairylandfuture.gateway.domain.service;

import com.fairylandfuture.gateway.common.enums.ChangeImpact;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.CorsConfig;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.EffectivePlugin;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.IpRestrictionConfig;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.RateLimit;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.RequestSizeConfig;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 判断一个插件的生效结果变化后,对访客的限制是放宽了还是收紧了。用于预览,提醒管理员注意放宽的变化。
 */
public class PluginChangePolicy {

    /**
     * before 和 after 是同一个插件对同一条规则的生效结果。效果相同时返回 null。
     */
    public ChangeImpact compare(EffectivePlugin before, EffectivePlugin after) {
        if (before.hasSameEffect(after)) {
            return null;
        }
        boolean cors = CorsConfig.NAME.equals(before.getName());
        if (before.isEnabled() != after.isEnabled()) {
            // 关闭限制是放宽;跨域相反,开启才是放宽
            return before.isEnabled() != cors ? ChangeImpact.RELAXED : ChangeImpact.TIGHTENED;
        }
        return switch (before.getName()) {
            case RateLimit.NAME -> rateLimit((RateLimit) before.getConfig(), (RateLimit) after.getConfig());
            case RequestSizeConfig.NAME -> requestSize((RequestSizeConfig) before.getConfig(),
                    (RequestSizeConfig) after.getConfig());
            case IpRestrictionConfig.NAME -> ip((IpRestrictionConfig) before.getConfig(),
                    (IpRestrictionConfig) after.getConfig());
            case CorsConfig.NAME -> cors((CorsConfig) before.getConfig(), (CorsConfig) after.getConfig());
            default -> ChangeImpact.CHANGED;
        };
    }

    /**
     * 提高或去掉任何一个周期的限额都算放宽。
     */
    private static ChangeImpact rateLimit(RateLimit before, RateLimit after) {
        boolean relaxed = relaxed(before.getSecond(), after.getSecond())
                || relaxed(before.getMinute(), after.getMinute())
                || relaxed(before.getHour(), after.getHour());
        return relaxed ? ChangeImpact.RELAXED : ChangeImpact.TIGHTENED;
    }

    private static boolean relaxed(Integer before, Integer after) {
        return before != null && (after == null || after > before);
    }

    private static ChangeImpact requestSize(RequestSizeConfig before, RequestSizeConfig after) {
        int compared = Long.compare(after.bytes(), before.bytes());
        return compared > 0 ? ChangeImpact.RELAXED : compared < 0 ? ChangeImpact.TIGHTENED : ChangeImpact.CHANGED;
    }

    /**
     * 网段之间可能互相包含,只按文字比较:同时有增加和删除时无法判断,需要人工核对。
     */
    private static ChangeImpact ip(IpRestrictionConfig before, IpRestrictionConfig after) {
        ChangeImpact allow = allowList(before.allowOrEmpty(), after.allowOrEmpty());
        ChangeImpact deny = denyList(before.denyOrEmpty(), after.denyOrEmpty());
        if (allow == ChangeImpact.RELAXED || deny == ChangeImpact.RELAXED) {
            return ChangeImpact.RELAXED;
        }
        if (allow == ChangeImpact.REVIEW || deny == ChangeImpact.REVIEW) {
            return ChangeImpact.REVIEW;
        }
        return allow == null && deny == null ? ChangeImpact.CHANGED : ChangeImpact.TIGHTENED;
    }

    /**
     * 白名单为空表示不限制。
     */
    private static ChangeImpact allowList(List<String> before, List<String> after) {
        if (before.isEmpty() != after.isEmpty()) {
            return before.isEmpty() ? ChangeImpact.TIGHTENED : ChangeImpact.RELAXED;
        }
        boolean added = !new HashSet<>(before).containsAll(after);
        boolean removed = !new HashSet<>(after).containsAll(before);
        return added && removed ? ChangeImpact.REVIEW
                : added ? ChangeImpact.RELAXED : removed ? ChangeImpact.TIGHTENED : null;
    }

    private static ChangeImpact denyList(List<String> before, List<String> after) {
        boolean added = !new HashSet<>(before).containsAll(after);
        boolean removed = !new HashSet<>(after).containsAll(before);
        return added && removed ? ChangeImpact.REVIEW
                : removed ? ChangeImpact.RELAXED : added ? ChangeImpact.TIGHTENED : null;
    }

    /**
     * 允许新的来源、方法、请求头,或者开始允许凭据,都算放宽。只改预检缓存时间不算。
     */
    private static ChangeImpact cors(CorsConfig before, CorsConfig after) {
        boolean relaxed = after.allowsAnyOrigin() && !before.allowsAnyOrigin()
                || !before.allowsAnyOrigin() && widened(before.getOrigins(), after.getOrigins())
                || !before.allowsCredentials() && after.allowsCredentials()
                || widened(before.getMethods(), after.getMethods())
                || widened(before.getHeaders(), after.getHeaders())
                || widened(orEmpty(before.getExposedHeaders()), orEmpty(after.getExposedHeaders()));
        if (relaxed) {
            return ChangeImpact.RELAXED;
        }
        Map<String, Object> beforeMap = new LinkedHashMap<>(before.toMap());
        Map<String, Object> afterMap = new LinkedHashMap<>(after.toMap());
        beforeMap.remove("maxAge");
        afterMap.remove("maxAge");
        return Objects.equals(beforeMap, afterMap) ? ChangeImpact.CHANGED : ChangeImpact.TIGHTENED;
    }

    /**
     * 暴露的响应头为 null 表示没有额外暴露。
     */
    private static List<String> orEmpty(List<String> headers) {
        return headers == null ? List.of() : headers;
    }

    /**
     * 为 null 表示不限制。
     */
    private static boolean widened(List<String> before, List<String> after) {
        if (before == null) {
            return false;
        }
        if (after == null) {
            return true;
        }
        Set<String> allowed = new HashSet<>(before);
        return !allowed.containsAll(after);
    }
}
