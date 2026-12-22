package com.fairylandfuture.gateway.interfaces.web.security;

import com.fairylandfuture.gateway.application.contract.shared.CurrentUser;
import com.fairylandfuture.gateway.application.service.SiteApplicationService;
import com.fairylandfuture.gateway.common.exception.DomainException;
import com.fairylandfuture.gateway.interfaces.web.shared.CallerAttribute;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.Map;

/**
 * 普通用户的权限,全部在这里检查。
 * 默认拒绝:新增的接口如果没有加到 {@link #allowed},只有管理员能访问。
 */
@Component
@RequiredArgsConstructor
class AccessInterceptor implements HandlerInterceptor, WebMvcConfigurer {

    private static final String API = "/api/v1/";
    private static final String SITE = API + "sites/{siteId}";

    private final SiteApplicationService sites;

    static boolean allowed(String method, String pattern) {
        return switch (pattern) {
            case API + "me", API + "sites", API + "api-keys", API + "api-keys/{keyId}" -> true;
            // 插件目录和表单定义。全局的插件设置不在这里,只有管理员能访问
            case API + "plugins", API + "plugins/{name}/schema" -> method.equals("GET") || method.equals("HEAD");
            case API + "upstreams", API + "upstreams/{id}" -> method.equals("GET") || method.equals("HEAD");
            // 这几个接口跨站点查询,由应用层按所有者过滤,普通用户只得到自己站点的。搜索结果里也没有用户
            case API + "overview", API + "certificates", API + "search" ->
                    method.equals("GET") || method.equals("HEAD");
            default -> pattern.equals(SITE) || pattern.startsWith(SITE + "/");
        };
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(this).addPathPatterns("/api/**");
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        CurrentUser caller = (CurrentUser) request.getAttribute(CallerAttribute.NAME);
        if (caller.isAdmin()) {
            return true;
        }
        // 用匹配到的接口定义判断,而不是请求的原始路径,避免编码或 ../ 造成误判
        String pattern = String.valueOf(request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE));
        if (!allowed(request.getMethod(), pattern)) {
            throw DomainException.forbidden("需要管理员权限");
        }
        if (pattern.equals(SITE) || pattern.startsWith(SITE + "/")) {
            checkOwner(request, caller);
        }
        return true;
    }

    /**
     * 他人的站点和不存在的站点返回同样的结果。
     */
    private void checkOwner(HttpServletRequest request, CurrentUser caller) {
        Map<?, ?> variables = (Map<?, ?>) request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE);
        String siteId = String.valueOf(variables.get("siteId"));
        boolean owned;
        try {
            owned = sites.isOwner(Long.parseLong(siteId), caller);
        } catch (NumberFormatException e) {
            owned = false;
        }
        if (!owned) {
            throw DomainException.siteNotFound(siteId);
        }
    }
}
