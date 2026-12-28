package com.fairylandfuture.gateway.interfaces.web.trace;

import com.fairylandfuture.gateway.application.contract.shared.CurrentUser;
import com.fairylandfuture.gateway.common.support.Elapsed;
import com.fairylandfuture.gateway.common.trace.Trace;
import com.fairylandfuture.gateway.interfaces.web.shared.CallerAttribute;
import com.fairylandfuture.gateway.interfaces.web.shared.KongForwarding;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.regex.Pattern;

/**
 * 为每个请求设置 trace id,并在结束时记一行访问日志。
 * 排在最前面,这样其他过滤器的日志也带有 trace id,没有通过认证的请求也会记录。
 */
@Slf4j
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
@RequiredArgsConstructor
public class TraceFilter extends OncePerRequestFilter {

    public static final String HEADER = "X-Trace-Id";
    /**
     * 保存 trace id 的请求属性,供 ErrorResponseController 使用。
     */
    public static final String ATTRIBUTE = "trace.id";
    private static final Pattern VALID_ID = Pattern.compile("[0-9a-f]{32}");

    private final KongForwarding forwarding;

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        long start = System.nanoTime();
        String id = forwarding.requestId(request).filter(value -> VALID_ID.matcher(value).matches())
                .orElseGet(Trace::newId);
        response.setHeader(HEADER, id);
        request.setAttribute(ATTRIBUTE, id);
        try (var _ = Trace.start(id)) {
            try {
                chain.doFilter(request, response);
            } catch (Throwable e) {
                // Tomcat 也会记录这个异常,但那时已经没有 trace id
                log.error("请求处理出错", e);
                record(request, HttpServletResponse.SC_INTERNAL_SERVER_ERROR, start);
                throw e;
            }
            record(request, response.getStatus(), start);
        }
    }

    /**
     * 不记录查询参数和请求头,避免误传的密钥进入日志。
     */
    private void record(HttpServletRequest request, int status, long start) {
        String path = request.getRequestURI();
        long millis = Elapsed.millisSince(start);
        if (path.equals("/healthz")) { // 每 10 秒一次
            log.debug("{} {} {},{} ms", request.getMethod(), path, status, millis);
            return;
        }
        CurrentUser caller = (CurrentUser) request.getAttribute(CallerAttribute.NAME);
        log.info("{} {} {},{} ms,用户 {},IP {}", request.getMethod(), path, status, millis,
                caller == null ? "-" : caller.getName(), forwarding.clientIp(request));
    }
}
