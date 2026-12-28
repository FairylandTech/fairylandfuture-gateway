package com.fairylandfuture.gateway.domain.repository;

import com.fairylandfuture.gateway.domain.model.search.valueobject.SearchKeyword;
import com.fairylandfuture.gateway.domain.model.user.UserDomain;

import java.util.List;
import java.util.Optional;

public interface UserRepository {

    /**
     * 按编号排序。
     */
    List<UserDomain> findAll();

    Optional<UserDomain> findById(long id);

    /**
     * 按用户名搜索,最多返回 limit 个。排序规则与站点的搜索相同。
     */
    List<UserDomain> search(SearchKeyword keyword, int limit);

    Optional<UserDomain> findByName(String name);

    /**
     * 返回新用户的编号。用户名已存在时抛出冲突异常。
     */
    long add(UserDomain user);

    void update(UserDomain user);

    /**
     * 名下还有站点时抛出冲突异常。
     */
    void remove(UserDomain user);
}
