package com.fairylandfuture.gateway.application.testkit;

import com.fairylandfuture.gateway.application.testkit.Rows.UserRow;
import com.fairylandfuture.gateway.common.exception.DomainException;
import com.fairylandfuture.gateway.domain.model.search.valueobject.SearchKeyword;
import com.fairylandfuture.gateway.domain.model.user.UserDomain;
import com.fairylandfuture.gateway.domain.repository.UserRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;

import java.util.Comparator;
import java.util.List;
import java.util.Optional;

final class MemoryUserRepository implements UserRepository {

    private final MemoryDatabase database;

    MemoryUserRepository(MemoryDatabase database) {
        this.database = database;
    }

    private static UserDomain toDomain(UserRow row) {
        return UserDomain.builder().id(row.id).name(row.name).role(row.role).enabled(row.enabled)
                .createdAt(row.createdAt).updatedAt(row.updatedAt).build();
    }

    @Override
    public List<UserDomain> findAll() {
        return database.users.stream().map(MemoryUserRepository::toDomain).toList();
    }

    @Override
    public Optional<UserDomain> findById(long id) {
        return database.users.find(row -> row.id == id).map(MemoryUserRepository::toDomain);
    }

    @Override
    public List<UserDomain> search(SearchKeyword keyword, int limit) {
        String value = keyword.getValue();
        return database.users.stream()
                .filter(row -> Matching.rank(row.name, value) < Matching.NONE)
                .sorted(Comparator.comparingInt((UserRow row) -> Matching.rank(row.name, value))
                        .thenComparing(row -> row.name).thenComparingLong(row -> row.id))
                .limit(limit).map(MemoryUserRepository::toDomain).toList();
    }

    @Override
    public Optional<UserDomain> findByName(String name) {
        return database.users.find(row -> row.name.equals(name)).map(MemoryUserRepository::toDomain);
    }

    @Override
    public long add(UserDomain user) {
        UserRow row = new UserRow();
        row.name = user.getName();
        row.role = user.getRole();
        row.enabled = user.isEnabled();
        try {
            return database.users.insert(row).id;
        } catch (DuplicateKeyException e) {
            throw DomainException.conflict("用户名已存在:" + user.getName());
        }
    }

    @Override
    public void update(UserDomain user) {
        database.users.find(row -> row.id == user.getId()).ifPresent(found -> database.users.update(found, row -> {
            row.role = user.getRole();
            row.enabled = user.isEnabled();
            row.updatedAt = database.now();
        }));
    }

    @Override
    public void remove(UserDomain user) {
        try {
            database.users.delete(row -> row.id == user.getId());
        } catch (DataIntegrityViolationException e) {
            throw DomainException.conflict("用户名下还有站点,请先转交或删除:" + user.getName());
        }
    }
}
