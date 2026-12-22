package com.fairylandfuture.gateway.interfaces.web.security;

import com.fairylandfuture.gateway.application.contract.command.AuditCommand;
import com.fairylandfuture.gateway.application.contract.shared.CurrentUser;
import com.fairylandfuture.gateway.application.service.AuditApplicationService;
import com.fairylandfuture.gateway.application.service.AuthenticationApplicationService;
import com.fairylandfuture.gateway.common.enums.ErrorCode;
import com.fairylandfuture.gateway.interfaces.rest.payload.Response;
import com.fairylandfuture.gateway.interfaces.web.shared.CallerAttribute;
import com.fairylandfuture.gateway.interfaces.web.shared.KongForwarding;
import com.fairylandfuture.gateway.interfaces.web.shared.LogText;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * 除健康检查、证书机构的域名验证和 API 文档外,所有请求都需要 API Key。能访问哪些内容由 AccessInterceptor 决定。
 * 默认拒绝:以后新增公开路径时要在 {@link #shouldNotFilter} 里明确列出。
 * 所有修改类请求都在这里统一记入操作日志,包括失败和被拒绝的。
 */
@Slf4j
@Component
@RequiredArgsConstructor
class ApiKeyFilter extends OncePerRequestFilter {

    private static final String PREFIX = "Bearer ";
    private static final int MAX_LOG_LENGTH = 500;
    /**
     * 匹配未解码的原始路径,并且要完整匹配。只比较前缀的话,可以用 ../ 绕到其他接口。
     */
    private static final Pattern PUBLIC = Pattern.compile(
            "/healthz|/\\.well-known/acme-challenge/[A-Za-z0-9_-]+"
                    + "|/ui/docs|/ui/api-docs(?:/swagger-config)?|/ui/swagger-ui/[a-z][a-z0-9.-]*");

    private final AuthenticationApplicationService authentication;
    private final AuditApplicationService audit;
    private final KongForwarding forwarding;
    private final JsonMapper json;

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return PUBLIC.matcher(request.getRequestURI()).matches();
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        Optional<CurrentUser> caller = header != null && header.startsWith(PREFIX)
                ? authentication.authenticate(header.substring(PREFIX.length())) : Optional.empty();
        if (caller.isPresent()) {
            request.setAttribute(CallerAttribute.NAME, caller.get());
            try {
                chain.doFilter(request, response);
            } finally {
                record(request, response.getStatus(), caller.get());
            }
            return;
        }
        if (header != null) { // 没有带密钥的多半是扫描,只记访问日志
            log.warn("API Key 不正确、已过期或用户已停用,IP {}", forwarding.clientIp(request));
        }
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        json.writeValue(response.getWriter(),
                Response.error(HttpServletResponse.SC_UNAUTHORIZED, ErrorCode.UNAUTHORIZED, "API Key 缺失或不正确"));
    }

    private void record(HttpServletRequest request, int status, CurrentUser caller) {
        if (request.getMethod().equals("GET") || request.getMethod().equals("HEAD")) {
            return;
        }
        audit.record(AuditCommand.builder()
                .userName(caller.getName())
                .method(request.getMethod())
                .path(LogText.truncate(request.getRequestURI(), MAX_LOG_LENGTH))
                .status(status)
                .detail(LogText.truncate((String) request.getAttribute(RequestAuditNotes.ATTRIBUTE), MAX_LOG_LENGTH))
                .ip(LogText.truncate(forwarding.clientIp(request), MAX_LOG_LENGTH))
                .build());
    }
}
