package com.fairylandfuture.gateway.interfaces.web.security;

import com.fairylandfuture.gateway.application.contract.shared.CurrentUser;
import com.fairylandfuture.gateway.interfaces.WebLayerTest;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.core.Ordered;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * 枚举全部接口,检查普通用户能访问哪些。新增接口时这里会失败,提醒确认普通用户能否访问。
 * 只看请求有没有通过权限检查,不执行控制器,所以比其他测试多一个拦截器,单独启动一个上下文。
 */
@Import(EndpointAccessTest.StopBeforeController.class)
class EndpointAccessTest extends WebLayerTest {

    private static final String PASSED = "通过";
    private static final String ADMIN_ONLY = "403 FORBIDDEN";
    private static final String NOT_OWNER = "404 SITE_NOT_FOUND";
    /**
     * 没有这个状态码,不会与真正的响应混淆。
     */
    private static final int PASSED_STATUS = 299;

    /**
     * 所有用户都能访问。其中跨站点的查询由应用层按调用方过滤。
     */
    private static final List<String> OPEN = List.of(
            "/me GET",
            "/overview GET",
            "/certificates GET",
            "/search GET",
            "/plugins GET",
            "/plugins/{name}/schema GET",
            "/sites GET",
            "/sites POST",
            "/upstreams GET",
            "/upstreams/{id} GET",
            "/api-keys GET",
            "/api-keys POST",
            "/api-keys/{keyId} DELETE");
    /**
     * 普通用户只能访问自己的站点,别人的与不存在的一样。
     */
    private static final List<String> OWN_SITE = List.of(
            "/sites/{siteId} GET",
            "/sites/{siteId} PUT",
            "/sites/{siteId} DELETE",
            "/sites/{siteId}/certificates GET",
            "/sites/{siteId}/certificates/retry POST",
            "/sites/{siteId}/certificates/{domain}/retry POST",
            "/sites/{siteId}/domains POST",
            "/sites/{siteId}/domains/move POST",
            "/sites/{siteId}/domains/{domain} DELETE",
            "/sites/{siteId}/keys GET",
            "/sites/{siteId}/keys POST",
            "/sites/{siteId}/keys/{keyId} DELETE",
            "/sites/{siteId}/plugins GET",
            "/sites/{siteId}/plugins/{name} PUT",
            "/sites/{siteId}/plugins/{name} DELETE",
            "/sites/{siteId}/plugins/{name}/preview POST",
            "/sites/{siteId}/releases GET",
            "/sites/{siteId}/releases POST",
            "/sites/{siteId}/releases/{number}/activate POST",
            "/sites/{siteId}/rules/{ruleId}/plugins GET",
            "/sites/{siteId}/rules/{ruleId}/plugins/effective GET",
            "/sites/{siteId}/rules/{ruleId}/plugins/{name} PUT",
            "/sites/{siteId}/rules/{ruleId}/plugins/{name} DELETE",
            "/sites/{siteId}/rules/{ruleId}/plugins/{name}/preview POST");
    private static final List<String> ADMIN_ENDPOINTS = List.of(
            "/global/plugins GET",
            "/global/plugins/{name} PUT",
            "/global/plugins/{name} DELETE",
            "/global/plugins/{name}/preview POST",
            "/upstreams POST",
            "/upstreams/{id} PUT",
            "/upstreams/{id} DELETE",
            "/users GET",
            "/users POST",
            "/users/{userId} GET",
            "/users/{userId} PUT",
            "/users/{userId} DELETE",
            "/users/{userId}/api-keys GET",
            "/users/{userId}/api-keys POST",
            "/audit-logs GET",
            "/system/certificate/retry POST",
            "/system/status GET");

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    RequestMappingHandlerMapping mappings;

    private static Map<String, String> expected(String open, String ownSite, String adminEndpoints) {
        Map<String, String> expected = new TreeMap<>();
        OPEN.forEach(endpoint -> expected.put(endpoint, open));
        OWN_SITE.forEach(endpoint -> expected.put(endpoint, ownSite));
        ADMIN_ENDPOINTS.forEach(endpoint -> expected.put(endpoint, adminEndpoints));
        return expected;
    }

    private static String outcome(MvcTestResult result) {
        int status = result.getResponse().getStatus();
        return status == PASSED_STATUS ? PASSED : status + " " + read(result, "$.errorCode");
    }

    /**
     * 以普通用户的身份访问别人的站点。
     */
    @Test
    void everyEndpointIsProtected() {
        assertThat(visitEveryEndpointAs(USER)).isEqualTo(expected(PASSED, NOT_OWNER, ADMIN_ONLY));
    }

    @Test
    void ownersReachTheirOwnSites() {
        owns(USER, 1);

        assertThat(visitEveryEndpointAs(USER)).isEqualTo(expected(PASSED, PASSED, ADMIN_ONLY));
    }

    @Test
    void adminsReachEverything() {
        assertThat(visitEveryEndpointAs(ADMIN)).isEqualTo(expected(PASSED, PASSED, PASSED));
        verify(sites, never()).isOwner(anyLong(), any());
    }

    /**
     * Spring 让能用 GET 的地址也能用 HEAD,权限要跟着一样。
     */
    @Test
    void headIsTreatedLikeGet() {
        String key = keyOf(USER);
        Map<String, Integer> actual = new TreeMap<>();
        Map<String, Integer> expected = new TreeMap<>();
        OPEN.stream().filter(endpoint -> endpoint.endsWith(" GET"))
                .forEach(endpoint -> expected.put(endpoint, PASSED_STATUS));
        ADMIN_ENDPOINTS.stream().filter(endpoint -> endpoint.endsWith(" GET"))
                .forEach(endpoint -> expected.put(endpoint, 403));
        expected.keySet().forEach(endpoint -> {
            String uri = "/api/v1" + endpoint.substring(0, endpoint.indexOf(' ')).replaceAll("\\{\\w+}", "1");
            actual.put(endpoint, mvc.head().uri(uri).header("Authorization", "Bearer " + key).exchange()
                    .getResponse().getStatus());
        });

        assertThat(actual).isEqualTo(expected);
    }

    /**
     * 路径里的编号都填 1。
     */
    private Map<String, String> visitEveryEndpointAs(CurrentUser caller) {
        String key = keyOf(caller);
        Map<String, String> actual = new TreeMap<>();
        mappings.getHandlerMethods().keySet().forEach(info -> info.getPatternValues().stream()
                .filter(pattern -> pattern.startsWith("/api/"))
                .forEach(pattern -> info.getMethodsCondition().getMethods().forEach(method -> {
                    var request = mvc.method(method.asHttpMethod()).uri(pattern.replaceAll("\\{\\w+}", "1"))
                            .header("Authorization", "Bearer " + key)
                            .contentType(pattern.endsWith("/releases") ? "application/zip" : "application/json");
                    actual.put(pattern.substring("/api/v1".length()) + " " + method,
                            outcome(request.content("{}").exchange()));
                })));
        return actual;
    }

    /**
     * 排在 AccessInterceptor 后面:请求走到这里,说明已经通过了权限检查。
     */
    @TestConfiguration
    static class StopBeforeController implements WebMvcConfigurer, HandlerInterceptor {

        @Override
        public void addInterceptors(InterceptorRegistry registry) {
            registry.addInterceptor(this).addPathPatterns("/api/**").order(Ordered.LOWEST_PRECEDENCE);
        }

        @Override
        public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
            response.setStatus(PASSED_STATUS);
            return false;
        }
    }
}
