package com.fairylandfuture.gateway.interfaces.web.shared;

import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.util.Optional;

/**
 * 读取 Kong 转发时添加的请求头。只有从 Kong 转发来的请求才采用,其他来源可以随意填写。
 */
@Component
@RequiredArgsConstructor
public class KongForwarding {

    /**
     * Kong 访问 manager 时,使用的就是管理接口所在的 IP。
     */
    @Value("${gateway.kong-admin-url}")
    private final URI kongAdminUrl;

    public String clientIp(HttpServletRequest request) {
        return header(request, "X-Real-IP").orElseGet(request::getRemoteAddr);
    }

    /**
     * Kong 的访问日志和错误日志里也有这个 id。
     */
    public Optional<String> requestId(HttpServletRequest request) {
        return header(request, "X-Kong-Request-Id");
    }

    private Optional<String> header(HttpServletRequest request, String name) {
        return request.getRemoteAddr().equals(kongAdminUrl.getHost())
                ? Optional.ofNullable(request.getHeader(name)) : Optional.empty();
    }
}
