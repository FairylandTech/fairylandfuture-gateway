package com.fairylandfuture.gateway.application.service;

import com.fairylandfuture.gateway.application.contract.result.upstream.UpstreamResult;
import com.fairylandfuture.gateway.application.testkit.FakeProxyServer.Mode;
import com.fairylandfuture.gateway.application.testkit.GatewayFixture;
import com.fairylandfuture.gateway.common.enums.ErrorCode;
import com.fairylandfuture.gateway.common.exception.DomainException.Type;
import com.fairylandfuture.gateway.common.exception.ProxyRejectedException;
import com.fairylandfuture.gateway.common.exception.ProxyUnavailableException;
import com.fairylandfuture.gateway.common.trace.Trace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Set;

import static com.fairylandfuture.gateway.application.testkit.Commands.proxy;
import static com.fairylandfuture.gateway.application.testkit.Commands.site;
import static com.fairylandfuture.gateway.application.testkit.DomainAssertions.assertRejected;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 后端的创建、修改和删除。规则里的后端不存在时怎样拒绝,见 SiteServiceTest.rejectsUnknownUpstream。
 */
class UpstreamServiceTest {

    private final GatewayFixture gateway = new GatewayFixture();

    private static String describe(UpstreamResult upstream) {
        return upstream.getId() + " " + upstream.getName() + " " + upstream.getTargets();
    }

    private List<String> listed() {
        return gateway.upstreamService.list().stream().map(UpstreamServiceTest::describe).toList();
    }

    /**
     * Kong 当前的配置里的后端,每条为“编号 地址”。
     */
    private List<String> delivered() {
        return gateway.configuration().getUpstreams().stream()
                .map(upstream -> upstream.getId() + " " + upstream.getTargets()).toList();
    }

    @Test
    void createsUpstreamAndDeliversIt() {
        UpstreamResult created = gateway.createUpstream("order-api", "backend:8080", "10.0.0.5:80");

        assertThat(describe(created)).isEqualTo("1 order-api [backend:8080, 10.0.0.5:80]");
        assertThat(describe(gateway.upstreamService.get(1))).isEqualTo(describe(created));
        assertThat(listed()).containsExactly(describe(created));
        assertThat(delivered()).containsExactly("1 [backend:8080, 10.0.0.5:80]");
    }

    @Test
    void changingTargetsReachesKong() {
        gateway.createUpstream("a", "a:80");

        UpstreamResult updated = gateway.upstreamService.update(1, "a", List.of("a:81", "b:82"));

        assertThat(describe(updated)).isEqualTo("1 a [a:81, b:82]");
        assertThat(listed()).containsExactly("1 a [a:81, b:82]");
        assertThat(delivered()).containsExactly("1 [a:81, b:82]");
    }

    /**
     * 站点按编号引用后端,改名后站点照常工作,查询站点时看到新的名称。
     */
    @Test
    void renamingKeepsTheSitesThatUseIt() {
        gateway.createUpstream("old", "a:80");
        gateway.createSite("a.example.com", "/", "old");

        gateway.upstreamService.update(1, "new", List.of("a:80"));

        assertThat(gateway.siteService.get(1).getRules().getFirst().getUpstream()).isEqualTo("new");
        assertThat(gateway.configuredSite(1).getRules().getFirst().getUpstreamId()).isEqualTo(1);
        assertRejected(() -> gateway.createSite("b.example.com", "/", "old"),
                Type.INVALID, ErrorCode.UPSTREAM_NOT_FOUND);
    }

    @Test
    void namesAreUnique() {
        gateway.createUpstream("a", "a:80");
        gateway.createUpstream("b", "b:80");
        int requests = gateway.proxy.requests.get();

        assertRejected(() -> gateway.createUpstream("a", "c:80"), Type.CONFLICT, ErrorCode.CONFLICT)
                .withMessage("后端名称已存在:a");
        assertRejected(() -> gateway.upstreamService.update(2, "a", List.of("b:80")),
                Type.CONFLICT, ErrorCode.CONFLICT).withMessage("后端名称已存在:a");

        assertThat(listed()).containsExactly("1 a [a:80]", "2 b [b:80]");
        assertThat(gateway.proxy.requests).hasValue(requests);
    }

    @Test
    void unknownUpstreamsAreNotFound() {
        assertRejected(() -> gateway.upstreamService.get(99), Type.NOT_FOUND, ErrorCode.NOT_FOUND)
                .withMessage("后端不存在:99");
        assertRejected(() -> gateway.upstreamService.update(99, "x", List.of("x:80")),
                Type.NOT_FOUND, ErrorCode.NOT_FOUND);
        assertRejected(() -> gateway.upstreamService.delete(99), Type.NOT_FOUND, ErrorCode.NOT_FOUND);
    }

    @Test
    void upstreamInUseCannotBeDeleted() {
        gateway.createUpstream("a", "a:80");
        gateway.createSite(site("a.example.com", proxy("/", "a"), proxy("/api/", "a")).name("商城").build());
        gateway.createSite(site("b.example.com", proxy("/", "a")).name("博客").build());

        assertRejected(() -> gateway.upstreamService.delete(1), Type.CONFLICT, ErrorCode.CONFLICT)
                .withMessageStartingWith("后端正在被站点使用:").withMessageContaining("商城").withMessageContaining("博客");
        assertThat(delivered()).hasSize(1);

        gateway.siteService.delete(1);
        gateway.siteService.delete(2);
        gateway.upstreamService.delete(1);

        assertThat(listed()).isEmpty();
        assertThat(gateway.proxy.loadedText()).as("Kong 里什么都没有了").isEmpty();
    }

    /**
     * 新建和修改都要经过 TargetPolicy,否则可以先登记一个普通地址,再改成网关自己的。
     */
    @ParameterizedTest
    @ValueSource(strings = {"admin-web:8080", "gw-admin-web:8080", "KONG:8001", "172.30.0.10:8001", "127.0.0.1:80",
            "169.254.169.254:80", "backend", "backend:0", "http://a:80"})
    void rejectsForbiddenTargets(String target) {
        GatewayFixture reserved = new GatewayFixture(settings -> settings.reservedTargets(
                Set.of("kong", "admin-web", "gw-admin-web"), "172.30.0.0/24"));
        reserved.createUpstream("a", "a:80");
        int requests = reserved.proxy.requests.get();

        assertRejected(() -> reserved.createUpstream("b", "b:80", target), Type.INVALID, ErrorCode.VALIDATION_FAILED);
        assertRejected(() -> reserved.upstreamService.update(1, "a", List.of(target)),
                Type.INVALID, ErrorCode.VALIDATION_FAILED);

        assertThat(reserved.upstreamService.list()).singleElement()
                .satisfies(kept -> assertThat(describe(kept)).isEqualTo("1 a [a:80]"));
        assertThat(reserved.proxy.requests).hasValue(requests);
    }

    @Test
    void rollsBackWhenKongFails() {
        gateway.createUpstream("a", "a:80");
        String before = gateway.proxy.loadedText();

        gateway.proxy.mode = Mode.UNAVAILABLE;
        assertThatThrownBy(() -> gateway.createUpstream("b", "b:80")).isInstanceOf(ProxyUnavailableException.class);
        assertThatThrownBy(() -> gateway.upstreamService.delete(1)).isInstanceOf(ProxyUnavailableException.class);
        gateway.proxy.mode = Mode.REJECT;
        assertThatThrownBy(() -> gateway.upstreamService.update(1, "b", List.of("b:80")))
                .isInstanceOf(ProxyRejectedException.class);

        assertThat(listed()).containsExactly("1 a [a:80]");
        assertThat(gateway.proxy.loadedText()).isEqualTo(before);
    }

    @Test
    void describesTheUpstreamInTheAuditLog() {
        gateway.createUpstream("a", "a:80");
        gateway.upstreamService.update(1, "b", List.of("b:80", "c:80"));
        gateway.upstreamService.delete(1);

        assertThat(gateway.audit.notes()).containsExactly("后端 a[a:80]", "后端 b[b:80, c:80]", "后端 b[b:80, c:80]");
    }

    /**
     * 与站点相同,一个请求的日志都带着它的 trace id。
     */
    @Test
    void logsChangesWithTheTraceIdOfTheCaller() {
        String traceId = Trace.newId();
        try (SiteServiceLogs logs = SiteServiceLogs.capture(); var _ = Trace.start(traceId)) {
            gateway.createUpstream("a", "a:80");
            gateway.upstreamService.update(1, "b", List.of("b:80"));
            gateway.upstreamService.delete(1);

            assertThat(logs.messages()).contains("后端 1 已创建,名称 a,地址 [a:80]",
                    "后端 1 已修改,名称 b,地址 [b:80]", "后端 1 已删除");
            assertThat(logs.traceIds()).containsOnly(traceId);
        }
    }
}
