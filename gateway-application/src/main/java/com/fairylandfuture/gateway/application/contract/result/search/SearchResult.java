package com.fairylandfuture.gateway.application.contract.result.search;

import com.fairylandfuture.gateway.application.contract.result.user.UserResult;
import com.fairylandfuture.gateway.domain.model.site.valueobject.SiteSearchHit;
import com.fairylandfuture.gateway.domain.model.upstream.valueobject.Target;
import com.fairylandfuture.gateway.domain.model.upstream.valueobject.UpstreamSearchHit;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.util.List;
import java.util.function.Function;

/**
 * 全局搜索的结果,按类别分组。users 只有管理员有,普通用户为 null。
 */
@Getter
@AllArgsConstructor
public class SearchResult {

    private final Group<SiteHit> sites;
    private final Group<UpstreamHit> upstreams;
    private final Group<UserResult> users;

    /**
     * 一个类别的结果。hasMore 表示还有更多结果没有返回。
     */
    @Getter
    @AllArgsConstructor
    public static class Group<T> {

        private final List<T> items;
        private final boolean hasMore;

        /**
         * found 最多比 limit 多一个,多出的一个只用来判断 hasMore。
         */
        public static <S, T> Group<T> of(List<S> found, int limit, Function<S, T> mapper) {
            return new Group<>(found.stream().limit(limit).map(mapper).toList(), found.size() > limit);
        }
    }

    /**
     * 找到的站点。matchedDomain 和 matchedDomainCount 见 SiteSearchHit。
     */
    @Getter
    @AllArgsConstructor
    public static class SiteHit {

        private final long id;
        private final String name;
        private final String owner;
        private final String externalRef;
        private final long domainCount;
        private final String matchedDomain;
        private final long matchedDomainCount;

        public static SiteHit of(SiteSearchHit hit) {
            return new SiteHit(hit.getId(), hit.getName(), hit.getOwnerName(), hit.getExternalRef(),
                    hit.getDomainCount(), hit.getMatchedDomain(), hit.getMatchedDomainCount());
        }
    }

    /**
     * 找到的后端。targets 是全部地址,写法是“主机:端口”。
     */
    @Getter
    @AllArgsConstructor
    public static class UpstreamHit {

        private final long id;
        private final String name;
        private final List<String> targets;
        private final String matchedTarget;

        public static UpstreamHit of(UpstreamSearchHit hit) {
            return new UpstreamHit(hit.getId(), hit.getName(),
                    hit.getTargets().stream().map(Target::toString).toList(), hit.getMatchedTarget());
        }
    }
}
