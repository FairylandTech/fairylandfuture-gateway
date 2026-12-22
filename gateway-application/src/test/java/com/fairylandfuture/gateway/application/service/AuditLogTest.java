package com.fairylandfuture.gateway.application.service;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fairylandfuture.gateway.application.contract.command.AuditCommand;
import com.fairylandfuture.gateway.application.contract.result.audit.AuditLogResult;
import com.fairylandfuture.gateway.application.contract.shared.CurrentUser;
import com.fairylandfuture.gateway.application.testkit.GatewayFixture;
import com.fairylandfuture.gateway.domain.model.audit.AuditLogDomain;
import com.fairylandfuture.gateway.domain.repository.AuditLogRepository;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessResourceFailureException;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

import static com.fairylandfuture.gateway.application.testkit.Commands.proxy;
import static com.fairylandfuture.gateway.application.testkit.Commands.site;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/**
 * 操作日志的写入和查询,以及删除站点时补充的说明。用户和 API Key 的说明见 UserTest 和 ApiKeyTest。
 */
class AuditLogTest {

    private final GatewayFixture gateway = new GatewayFixture();

    private static AuditCommand entry(String user, String method, String path, int status, String detail) {
        return AuditCommand.builder().userName(user).method(method).path(path).status(status).detail(detail)
                .ip("203.0.113.9").build();
    }

    private static String describe(AuditLogResult log) {
        return log.getUserName() + " " + log.getMethod() + " " + log.getPath() + " " + log.getStatus() + " "
                + log.getDetail() + " " + log.getIp();
    }

    @Test
    void recordsRequestsAndReadsThemInPages() {
        gateway.auditService.record(entry("alice", "POST", "/api/v1/sites", 201, null));
        gateway.auditService.record(entry("bob", "DELETE", "/api/v1/sites/1", 404, null));
        gateway.auditService.record(entry("alice", "DELETE", "/api/v1/sites/1", 204, "站点 测试站点(a.example.com)"));

        List<AuditLogResult> logs = gateway.auditService.findBefore(Long.MAX_VALUE, 100);

        assertThat(logs).extracting(AuditLogTest::describe).containsExactly(
                "alice DELETE /api/v1/sites/1 204 站点 测试站点(a.example.com) 203.0.113.9",
                "bob DELETE /api/v1/sites/1 404 null 203.0.113.9",
                "alice POST /api/v1/sites 201 null 203.0.113.9");
        assertThat(logs).extracting(AuditLogResult::getId).containsExactly(3L, 2L, 1L);
        assertThat(logs).allSatisfy(log -> assertThat(log.getCreatedAt())
                .isCloseTo(Instant.now(), within(1, ChronoUnit.MINUTES)));
        assertThat(gateway.auditService.findBefore(logs.getFirst().getId(), 1)).as("接着上一页最后一条的编号往下读")
                .extracting(AuditLogResult::getUserName).containsExactly("bob");
        assertThat(gateway.auditService.findBefore(1, 100)).isEmpty();
    }

    @Test
    void limitsThePageSize() {
        for (int i = 0; i < 501; i++) {
            gateway.auditService.record(entry("alice", "POST", "/api/v1/sites", 201, null));
        }

        assertThat(gateway.auditService.findBefore(Long.MAX_VALUE, 100_000)).as("一次最多 500 条").hasSize(500);
        assertThat(gateway.auditService.findBefore(Long.MAX_VALUE, 500)).hasSize(500);
        assertThat(gateway.auditService.findBefore(Long.MAX_VALUE, 2)).hasSize(2);
        assertThat(gateway.auditService.findBefore(Long.MAX_VALUE, 0)).as("至少返回一条").hasSize(1);
        assertThat(gateway.auditService.findBefore(Long.MAX_VALUE, -3)).hasSize(1);
    }

    /**
     * 记录时请求的操作已经完成,不能因为操作日志写不进去就向调用方报错。
     */
    @Test
    void failureToRecordIsLoggedNotThrown() {
        DataAccessResourceFailureException failure = new DataAccessResourceFailureException("连接已断开");
        AuditApplicationService service = new AuditApplicationService(new AuditLogRepository() {

            @Override
            public void add(AuditLogDomain log) {
                throw failure;
            }

            @Override
            public List<AuditLogDomain> findBefore(long before, int limit) {
                return List.of();
            }
        });
        Logger logger = (Logger) LoggerFactory.getLogger(AuditApplicationService.class);
        ListAppender<ILoggingEvent> logged = new ListAppender<>();
        logged.start();
        logger.addAppender(logged);
        try {
            service.record(entry("alice", "DELETE", "/api/v1/sites/1", 204, "站点 测试站点"));
        } finally {
            logger.detachAppender(logged);
        }

        assertThat(logged.list).singleElement().satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.ERROR);
            assertThat(event.getFormattedMessage()).isEqualTo("操作日志写入失败:alice DELETE /api/v1/sites/1");
            assertThat(event.getThrowableProxy().getMessage()).isEqualTo("连接已断开");
        });
    }

    @Test
    void deletingASiteNotesWhatWasDeleted() {
        gateway.createUpstream("web", "web:80");
        CurrentUser alice = gateway.createUser("alice");
        gateway.siteService.create(alice, site("a.example.com", proxy("/", "web")).build());
        gateway.audit.clear();

        gateway.siteService.delete(1);

        assertThat(gateway.audit.notes()).as("删除之后查不到了,说明里要写清删掉的是哪个站点、是谁的")
                .containsExactly("站点 测试站点(a.example.com),所有者 alice");
    }
}
