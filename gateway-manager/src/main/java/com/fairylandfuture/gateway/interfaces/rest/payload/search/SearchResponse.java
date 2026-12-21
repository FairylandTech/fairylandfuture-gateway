package com.fairylandfuture.gateway.interfaces.rest.payload.search;

import com.fairylandfuture.gateway.application.contract.result.search.SearchResult;
import com.fairylandfuture.gateway.application.contract.result.user.UserResult;
import com.fairylandfuture.gateway.interfaces.rest.payload.user.UserResponse;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.util.List;

/**
 * 全局搜索的结果,按类别分组。每个类别里,完全相同的在前,其次是开头相同的,最后是包含的,同一档按名称排序。
 */
@Getter
@AllArgsConstructor
public class SearchResponse {

    @Schema(description = "站点。名称、外部标识或任意一个域名包含关键字即可,一个站点只出现一次")
    private final SiteHits sites;
    @Schema(description = "后端。名称或任意一个地址包含关键字即可。所有用户都能搜索")
    private final UpstreamHits upstreams;
    @Schema(description = "用户,按用户名匹配。只有管理员有这一类,普通用户为 null")
    private final UserHits users;

    public static SearchResponse of(SearchResult result) {
        SearchResult.Group<SearchResult.SiteHit> sites = result.getSites();
        SearchResult.Group<SearchResult.UpstreamHit> upstreams = result.getUpstreams();
        SearchResult.Group<UserResult> users = result.getUsers();
        return new SearchResponse(
                new SiteHits(sites.getItems().stream().map(SiteHit::of).toList(), sites.isHasMore()),
                new UpstreamHits(upstreams.getItems().stream().map(UpstreamHit::of).toList(), upstreams.isHasMore()),
                users == null ? null
                        : new UserHits(users.getItems().stream().map(UserResponse::of).toList(), users.isHasMore()));
    }

    @Getter
    @AllArgsConstructor
    public static class SiteHits {

        @Schema(description = "找到的站点,最多 limit 个")
        private final List<SiteHit> items;
        @Schema(description = "是否还有更多站点没有返回")
        private final boolean hasMore;
    }

    @Getter
    @AllArgsConstructor
    public static class UpstreamHits {

        @Schema(description = "找到的后端,最多 limit 个")
        private final List<UpstreamHit> items;
        @Schema(description = "是否还有更多后端没有返回")
        private final boolean hasMore;
    }

    @Getter
    @AllArgsConstructor
    public static class UserHits {

        @Schema(description = "找到的用户,最多 limit 个")
        private final List<UserResponse> items;
        @Schema(description = "是否还有更多用户没有返回")
        private final boolean hasMore;
    }

    /**
     * 找到的站点。只带有列表和跳转需要的内容,完整的内容用“查看站点”的接口获取。
     */
    @Getter
    @AllArgsConstructor
    public static class SiteHit {

        @Schema(description = "编号")
        private final long id;
        @Schema(description = "名称")
        private final String name;
        @Schema(description = "所有者的用户名")
        private final String owner;
        @Schema(description = "调用方自己的标识,没有设置时为 null")
        private final String externalRef;
        @Schema(description = "站点全部域名的数量")
        private final long domainCount;
        @Schema(description = "按绑定顺序第一个包含关键字的域名。只有名称或外部标识匹配时为 null")
        private final String matchedDomain;
        @Schema(description = "包含关键字的域名的数量。只有名称或外部标识匹配时为 0")
        private final long matchedDomainCount;

        static SiteHit of(SearchResult.SiteHit hit) {
            return new SiteHit(hit.getId(), hit.getName(), hit.getOwner(), hit.getExternalRef(),
                    hit.getDomainCount(), hit.getMatchedDomain(), hit.getMatchedDomainCount());
        }
    }

    /**
     * 找到的后端。
     */
    @Getter
    @AllArgsConstructor
    public static class UpstreamHit {

        @Schema(description = "编号")
        private final long id;
        @Schema(description = "名称")
        private final String name;
        @Schema(description = "全部地址,格式为“主机:端口”")
        private final List<String> targets;
        @Schema(description = "第一个包含关键字的地址。只有名称匹配时为 null")
        private final String matchedTarget;

        static UpstreamHit of(SearchResult.UpstreamHit hit) {
            return new UpstreamHit(hit.getId(), hit.getName(), hit.getTargets(), hit.getMatchedTarget());
        }
    }
}
