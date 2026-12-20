package com.fairylandfuture.gateway.infrastructure.persistence.repository;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fairylandfuture.gateway.common.exception.DomainException;
import com.fairylandfuture.gateway.domain.model.search.valueobject.SearchKeyword;
import com.fairylandfuture.gateway.domain.model.user.UserDomain;
import com.fairylandfuture.gateway.domain.repository.UserRepository;
import com.fairylandfuture.gateway.infrastructure.persistence.dataobject.user.UserDO;
import com.fairylandfuture.gateway.infrastructure.persistence.mapper.UserMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
@RequiredArgsConstructor
class UserRepositoryImpl implements UserRepository {

    private final UserMapper users;

    private static UserDomain toDomain(UserDO row) {
        return UserDomain.builder()
                .id(row.getId())
                .name(row.getName())
                .role(row.getRole())
                .enabled(row.getEnabled())
                .createdAt(row.getCreatedAt())
                .updatedAt(row.getUpdatedAt())
                .build();
    }

    @Override
    public List<UserDomain> findAll() {
        return users.selectList(Wrappers.<UserDO>lambdaQuery().orderByAsc(UserDO::getId)).stream()
                .map(UserRepositoryImpl::toDomain).toList();
    }

    @Override
    public Optional<UserDomain> findById(long id) {
        return Optional.ofNullable(users.selectById(id)).map(UserRepositoryImpl::toDomain);
    }

    @Override
    public List<UserDomain> search(SearchKeyword keyword, int limit) {
        String value = keyword.getValue();
        return users.search(value, LikePatterns.prefix(value), LikePatterns.contains(value), limit).stream()
                .map(UserRepositoryImpl::toDomain).toList();
    }

    @Override
    public Optional<UserDomain> findByName(String name) {
        return Optional.ofNullable(users.selectOne(Wrappers.<UserDO>lambdaQuery().eq(UserDO::getName, name)))
                .map(UserRepositoryImpl::toDomain);
    }

    @Override
    public long add(UserDomain user) {
        UserDO row = new UserDO();
        row.setName(user.getName());
        row.setRole(user.getRole());
        row.setEnabled(user.isEnabled());
        try {
            users.insert(row);
        } catch (DuplicateKeyException e) { // 同时创建同名用户时,先查询再插入挡不住,由唯一约束保证
            throw DomainException.conflict("用户名已存在:" + user.getName());
        }
        return row.getId();
    }

    @Override
    public void update(UserDomain user) {
        UserDO row = new UserDO();
        row.setId(user.getId());
        row.setRole(user.getRole());
        row.setEnabled(user.isEnabled());
        users.updateById(row);
    }

    @Override
    public void remove(UserDomain user) {
        try {
            users.deleteById(user.getId());
        } catch (DataIntegrityViolationException e) { // 外键保证,不会和新建站点冲突
            throw DomainException.conflict("用户名下还有站点,请先转交或删除:" + user.getName());
        }
    }
}
