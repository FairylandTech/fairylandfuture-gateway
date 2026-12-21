package com.fairylandfuture.gateway.application.service;

import com.fairylandfuture.gateway.application.contract.result.user.UserResult;
import com.fairylandfuture.gateway.application.port.AuditNotes;
import com.fairylandfuture.gateway.common.enums.UserRole;
import com.fairylandfuture.gateway.common.exception.DomainException;
import com.fairylandfuture.gateway.domain.model.user.UserDomain;
import com.fairylandfuture.gateway.domain.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;

@Slf4j
@Service
@RequiredArgsConstructor
public class UserServiceApplication {

    private final UserRepository users;
    private final AuditNotes audit;

    public List<UserResult> list() {
        return users.findAll().stream().map(UserResult::of).toList();
    }

    public UserResult get(long id) {
        return UserResult.of(find(id));
    }

    private UserDomain find(long id) {
        return users.findById(id).orElseThrow(() -> DomainException.notFound("用户不存在:" + id));
    }

    public UserResult create(String name, UserRole role) {
        // 常见的重名在这里发现;同时提交的同名请求由 users.add 按唯一约束拒绝
        if (users.findByName(name).isPresent()) {
            throw DomainException.conflict("用户名已存在:" + name);
        }
        audit.note("用户 " + name + "," + role);
        UserDomain created = find(users.add(UserDomain.create(name, role)));
        log.info("用户 {} 已创建,编号 {},角色 {}", name, created.getId(), role);
        return UserResult.of(created);
    }

    /**
     * 停用后,该用户的所有密钥立即失效,站点继续运行。
     */
    public UserResult update(long id, UserRole role, boolean enabled) {
        UserDomain user = find(id);
        user.modify(role, enabled);
        users.update(user);
        audit.note("用户 " + user.getName() + "," + role + (enabled ? "" : ",已停用"));
        log.info("用户 {} 已修改,角色 {},{}", user.getName(), role, enabled ? "启用" : "停用");
        return get(id);
    }

    /**
     * 名下还有站点时不能删除,需要先转交或删除站点。
     */
    public void delete(long id) {
        UserDomain user = find(id);
        user.checkRemovable();
        audit.note("用户 " + user.getName());
        users.remove(user);
        log.info("用户 {} 已删除", user.getName());
    }
}
