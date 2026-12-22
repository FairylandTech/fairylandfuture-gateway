package com.fairylandfuture.gateway.infrastructure.persistence.repository;

import com.fairylandfuture.gateway.domain.model.audit.AuditLogDomain;
import com.fairylandfuture.gateway.infrastructure.InfrastructureTest;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

/**
 * 操作日志的写入和翻页。记录哪些请求、说明里写什么、每页数量的上限由接口层和应用层决定。
 */
class AuditLogRepositoryTest extends InfrastructureTest {

    private static AuditLogDomain entry(String user, String method, String path, int status, String detail) {
        return AuditLogDomain.builder().userName(user).method(method).path(path).status(status).detail(detail)
                .ip("203.0.113.7").build();
    }

    @Test
    void storesEntriesAndReadsNewestFirst() {
        auditLogs.add(entry("alice", "POST", "/api/v1/sites", 201, "站点 测试站点(a.example.com),所有者 alice"));
        auditLogs.add(entry("bob", "DELETE", "/api/v1/sites/1", 404, null));
        auditLogs.add(AuditLogDomain.builder().userName("alice").method("DELETE").path("/api/v1/sites/1").status(204)
                .detail("站点 测试站点(a.example.com),所有者 alice").ip("2001:db8::1").build());

        List<AuditLogDomain> logs = auditLogs.findBefore(Long.MAX_VALUE, 10);

        assertThat(logs).extracting(AuditLogDomain::getUserName, AuditLogDomain::getMethod, AuditLogDomain::getPath,
                        AuditLogDomain::getStatus, AuditLogDomain::getDetail, AuditLogDomain::getIp)
                .containsExactly(
                        tuple("alice", "DELETE", "/api/v1/sites/1", 204, "站点 测试站点(a.example.com),所有者 alice",
                                "2001:db8::1"),
                        tuple("bob", "DELETE", "/api/v1/sites/1", 404, null, "203.0.113.7"),
                        tuple("alice", "POST", "/api/v1/sites", 201, "站点 测试站点(a.example.com),所有者 alice",
                                "203.0.113.7"));
        assertThat(logs).extracting(AuditLogDomain::getId)
                .doesNotContainNull().doesNotHaveDuplicates().isSortedAccordingTo(Comparator.reverseOrder());
        assertThat(logs).allSatisfy(log -> assertThat(log.getCreatedAt()).isNotNull());
    }

    @Test
    void pagesWithBeforeAndLimit() {
        for (int i = 1; i <= 5; i++) {
            auditLogs.add(entry("user-" + i, "POST", "/api/v1/sites", 201, null));
        }

        List<String> seen = new ArrayList<>();
        List<Integer> sizes = new ArrayList<>();
        long before = Long.MAX_VALUE;
        for (int page = 0; page < 4; page++) {
            List<AuditLogDomain> logs = auditLogs.findBefore(before, 2);
            sizes.add(logs.size());
            logs.forEach(log -> seen.add(log.getUserName()));
            if (!logs.isEmpty()) {
                before = logs.getLast().getId();
            }
        }

        assertThat(sizes).containsExactly(2, 2, 1, 0);
        assertThat(seen).containsExactly("user-5", "user-4", "user-3", "user-2", "user-1");
        long newest = auditLogs.findBefore(Long.MAX_VALUE, 1).getFirst().getId();
        assertThat(auditLogs.findBefore(newest, 1)).as("不包含 before 自己")
                .extracting(AuditLogDomain::getUserName).containsExactly("user-4");
        assertThat(auditLogs.findBefore(0, 10)).isEmpty();
    }

    /**
     * 日志里保存的是当时的用户名,不随用户删除。
     */
    @Test
    void keepsEntriesOfRemovedUsers() {
        long alice = user("alice");
        auditLogs.add(entry("alice", "POST", "/api/v1/api-keys", 201, "API Key ci(gwk_abcdef…)"));

        users.remove(users.findById(alice).orElseThrow());

        assertThat(auditLogs.findBefore(Long.MAX_VALUE, 10)).extracting(AuditLogDomain::getUserName,
                AuditLogDomain::getDetail).containsExactly(tuple("alice", "API Key ci(gwk_abcdef…)"));
    }
}
