package com.fairylandfuture.gateway.application.service;

import com.fairylandfuture.gateway.application.contract.result.search.SearchResult.Group;
import com.fairylandfuture.gateway.application.contract.result.search.SearchResult.SiteHit;
import com.fairylandfuture.gateway.application.contract.result.search.SearchResult.UpstreamHit;
import com.fairylandfuture.gateway.application.contract.result.search.SearchResult;
import com.fairylandfuture.gateway.application.contract.result.user.UserResult;
import com.fairylandfuture.gateway.application.contract.shared.CurrentUser;
import com.fairylandfuture.gateway.domain.model.search.valueobject.SearchKeyword;
import com.fairylandfuture.gateway.domain.repository.SiteRepository;
import com.fairylandfuture.gateway.domain.repository.UpstreamRepository;
import com.fairylandfuture.gateway.domain.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * 按关键字同时搜索站点、后端和用户。只查询,不经过 ConfigPublisher。
 */
@Service
@RequiredArgsConstructor
public class SearchApplicationService {

    /**
     * 每个类别最多返回的数量。
     */
    public static final int MAX_LIMIT = 20;

    private final SiteRepository sites;
    private final UpstreamRepository upstreams;
    private final UserRepository users;

    /**
     * 管理员搜索全部站点和用户,普通用户只搜索自己的站点,没有用户这一类。后端所有人都能查看,不区分。
     * limit 是每个类别的数量,超出 1 到 MAX_LIMIT 时取最接近的值。
     */
    public SearchResult search(CurrentUser caller, String q, int limit) {
        SearchKeyword keyword = SearchKeyword.parse(q);
        int size = Math.clamp(limit, 1, MAX_LIMIT);
        // 多查一个,用来判断还有没有更多
        Group<SiteHit> siteHits = Group.of(
                sites.search(keyword, caller.isAdmin() ? null : caller.getUserId(), size + 1), size, SiteHit::of);
        Group<UpstreamHit> upstreamHits = Group.of(upstreams.search(keyword, size + 1), size, UpstreamHit::of);
        Group<UserResult> userHits = caller.isAdmin()
                ? Group.of(users.search(keyword, size + 1), size, UserResult::of) : null;
        return new SearchResult(siteHits, upstreamHits, userHits);
    }
}
