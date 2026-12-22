package com.fairylandfuture.gateway.interfaces;

import com.fairylandfuture.gateway.application.contract.shared.CurrentUser;
import com.fairylandfuture.gateway.application.publish.ConfigPublisher;
import com.fairylandfuture.gateway.application.service.ApiKeyServiceApplication;
import com.fairylandfuture.gateway.application.service.AuditServiceApplication;
import com.fairylandfuture.gateway.application.service.AuthenticationServiceApplication;
import com.fairylandfuture.gateway.application.service.CertificateIssuer;
import com.fairylandfuture.gateway.application.service.CertificateServiceApplication;
import com.fairylandfuture.gateway.application.service.OverviewServiceApplication;
import com.fairylandfuture.gateway.application.service.PluginServiceApplication;
import com.fairylandfuture.gateway.application.service.ReleaseServiceApplication;
import com.fairylandfuture.gateway.application.service.SearchServiceApplication;
import com.fairylandfuture.gateway.application.service.SiteHostServiceApplication;
import com.fairylandfuture.gateway.application.service.SiteKeyServiceApplication;
import com.fairylandfuture.gateway.application.service.SiteServiceApplication;
import com.fairylandfuture.gateway.application.service.SystemServiceApplication;
import com.fairylandfuture.gateway.application.service.UpstreamServiceApplication;
import com.fairylandfuture.gateway.application.service.UserServiceApplication;
import com.fairylandfuture.gateway.common.enums.UserRole;
import com.jayway.jsonpath.JsonPath;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import java.nio.charset.StandardCharsets;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.willReturn;

/**
 * 只启动接口层:控制器、过滤器、权限拦截、错误响应和 API 文档都与正式运行时相同,应用层换成 Mockito 的模拟对象,没有数据库。
 * 所有子类共用一个 Spring 上下文,每个测试方法结束后模拟对象恢复原状。
 *
 * <p>用法:继承这个类,用 {@code given(...)} 设定应用服务返回什么或抛出什么,用 {@link #call} 发请求,再检查状态码和 JSON:
 * {@snippet :
 * class UpstreamControllerTest extends WebLayerTest {
 *
 *     @Test
 *     void returnsTheUpstream() {
 *         given(upstreams.get(7)).willReturn(new UpstreamResult(7, "web", List.of("web:80")));
 *
 *         assertThat(call(HttpMethod.GET, "/api/v1/upstreams/7", null)).hasStatusOk().bodyJson()
 *                 .isLenientlyEqualTo("""
 *                         {"data":{"id":7,"name":"web","targets":["web:80"]}}""");
 *     }
 *
 *     @Test
 *     void rejectsBadNames() {
 *         assertThat(call(HttpMethod.POST, "/api/v1/upstreams", """
 *                 {"name":"Bad Name","targets":["a:80"]}""")).hasStatus(422);
 *         verifyNoInteractions(upstreams);
 *     }
 *
 *     @Test
 *     void reportsConflicts() {
 *         given(upstreams.create(any(), any())).willThrow(DomainException.conflict("后端 a 已经存在"));
 *
 *         assertThat(call(HttpMethod.POST, "/api/v1/upstreams", """
 *                 {"name":"a","targets":["a:80"]}""")).hasStatus(409).bodyJson()
 *                 .isLenientlyEqualTo("""
 *                         {"errorCode":"CONFLICT","message":"后端 a 已经存在","data":null}""");
 *     }
 * }
 * }
 *
 * <ul>
 * <li>{@link #call} 以管理员 {@link #ADMIN} 的身份调用,{@link #callAs} 以指定的调用方调用,例如普通用户 {@link #USER}。
 * 控制器收到的调用方就是传入的那个对象,可以用 {@code same(USER)} 核对。
 * 这两个方法还会检查响应里的 code 与 HTTP 状态码相同,所以响应必须是统一格式的 JSON,或者是 204。</li>
 * <li>普通用户访问 {@code /api/v1/sites/{siteId}} 及其下面的路径时,先用 {@link #owns} 声明站点是他的,否则返回 404。</li>
 * <li>没有设定的方法返回 Mockito 的默认值:对象为 null,列表为空,Optional 为空。控制器拿到 null 会返回 500。</li>
 * <li>已经设定为抛出异常的方法要改成别的结果时,用 {@code willReturn(...).given(service).method()} 的写法。
 * {@code given(service.method())} 会先调用一次,把原来设定的异常抛出来。</li>
 * <li>请求体不是 JSON、要自己加请求头或改来源地址时,用 {@link #request} 得到带好密钥的请求,
 * 设置后调用 {@code exchange()}。不需要密钥的地址(健康检查、API 文档)直接用 {@link #mvc}。</li>
 * <li>结果用 AssertJ 检查:{@code assertThat(result).hasStatus(422).bodyJson()...}。
 * 响应里有中文时用 {@link #text} 取正文,用 {@link #read} 按 JsonPath 取值。</li>
 * <li>要核对应用服务收到的内容时,用 {@code verify(...)} 和 {@code ArgumentCaptor}。</li>
 * </ul>
 *
 * <p>这里不验证应用层和数据库的行为。“重名时返回 409”要分成两半:接口层验证应用服务抛出冲突时返回 409,
 * 应用层验证重名时会抛出冲突。
 *
 * <p>接口层新用到一个应用层的 Bean 时,在这里加一个 {@code @MockitoBean},否则上下文不能启动。
 * 子类自己声明 {@code @MockitoBean} 或 {@code @Import} 时会另外启动一个上下文,
 * 只在确实需要不同的上下文时才这样做,例如 EndpointAccessTest。
 */
@SpringBootTest(classes = WebLayerTest.Application.class, properties = {
        // 以下几项来自 gateway-bootstrap 的 application.yml,这个模块读不到它,所以在这里重复。
        // 两边要保持一致,由 WebLayerSettingsTest 检查
        "spring.jackson.mapper.sort-properties-alphabetically=false",
        "spring.jackson.deserialization.fail-on-unknown-properties=true",
        "springdoc.paths-to-match=/api/**",
        "springdoc.api-docs.path=/ui/api-docs",
        "springdoc.swagger-ui.path=/ui/docs",
        "springdoc.swagger-ui.default-models-expand-depth=-1",
        "springdoc.swagger-ui.operations-sorter=alpha",
        "springdoc.swagger-ui.layout=BaseLayout",
        "springdoc.override-with-generic-response=false",
        "logging.pattern.correlation=[%X{traceId:--}] ",
        // application.yml 里是 ${KONG_ADMIN_URL:http://172.30.0.10:8001},这里固定为默认值,不受环境变量影响
        "gateway.kong-admin-url=http://" + WebLayerTest.KONG_ADDRESS + ":8001"})
@AutoConfigureMockMvc
public abstract class WebLayerTest {

    /**
     * Kong 访问 manager 时的来源地址。只有从这个地址来的请求,X-Real-IP 和 X-Kong-Request-Id 才被采用。
     */
    protected static final String KONG_ADDRESS = "172.30.0.10";
    /**
     * 内置的管理员。
     */
    protected static final CurrentUser ADMIN = new CurrentUser(1, "admin", UserRole.ADMIN, null);
    /**
     * 一个普通用户。需要第二个时用 {@link #user}。
     */
    protected static final CurrentUser USER = user(2, "alice");

    @Autowired
    protected MockMvcTester mvc;

    @MockitoBean
    protected AuthenticationServiceApplication authentication;
    @MockitoBean
    protected AuditServiceApplication audit;
    @MockitoBean
    protected SiteServiceApplication sites;
    @MockitoBean
    protected SiteHostServiceApplication siteHosts;
    @MockitoBean
    protected SiteKeyServiceApplication siteKeys;
    @MockitoBean
    protected ReleaseServiceApplication releases;
    @MockitoBean
    protected CertificateServiceApplication certificates;
    @MockitoBean
    protected PluginServiceApplication plugins;
    @MockitoBean
    protected UpstreamServiceApplication upstreams;
    @MockitoBean
    protected UserServiceApplication users;
    @MockitoBean
    protected ApiKeyServiceApplication apiKeys;
    @MockitoBean
    protected OverviewServiceApplication overview;
    @MockitoBean
    protected SearchServiceApplication search;
    @MockitoBean
    protected SystemServiceApplication system;
    /**
     * 这两个只有定时任务使用。
     */
    @MockitoBean
    protected ConfigPublisher publisher;
    @MockitoBean
    protected CertificateIssuer issuer;

    protected static CurrentUser user(long id, String name) {
        return new CurrentUser(id, name, UserRole.USER, null);
    }

    /**
     * 响应的正文。中文不会乱码。
     */
    protected static String text(MvcTestResult result) {
        return new String(result.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8);
    }

    /**
     * 按 JsonPath 从响应里取值,例如 {@code read(result, "$.data.id")}。
     */
    protected static <T> T read(MvcTestResult result, String path) {
        return JsonPath.read(text(result), path);
    }

    /**
     * 以管理员的身份调用。body 是 JSON,没有请求体时为 null。
     */
    protected MvcTestResult call(HttpMethod method, String uri, String body) {
        return callAs(ADMIN, method, uri, body);
    }

    protected MvcTestResult callAs(CurrentUser caller, HttpMethod method, String uri, String body) {
        return callWithKey(keyOf(caller), method, uri, body);
    }

    /**
     * 用没有登记过的密钥调用时,相当于密钥不正确、已过期或用户已停用:应用层对这几种情况都返回空。
     */
    protected MvcTestResult callWithKey(String key, HttpMethod method, String uri, String body) {
        var request = mvc.method(method).uri(uri).header("Authorization", "Bearer " + key);
        if (body != null) {
            request = request.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        MvcTestResult result = request.exchange();
        int status = result.getResponse().getStatus();
        if (status != 204) {
            assertThat(result).as("code 与 HTTP 状态码相同").bodyJson().extractingPath("$.code").isEqualTo(status);
        }
        return result;
    }

    /**
     * 带好调用方密钥的请求,还没有发出。
     */
    protected MockMvcTester.MockMvcRequestBuilder request(CurrentUser caller, HttpMethod method, String uri) {
        return mvc.method(method).uri(uri).header("Authorization", "Bearer " + keyOf(caller));
    }

    /**
     * 让应用层认识这个调用方,返回他的密钥。
     */
    protected String keyOf(CurrentUser caller) {
        String key = "key-of-" + caller.getName();
        // 这种写法不会调用原来的设定:子类可能已经让它抛出异常
        willReturn(Optional.of(caller)).given(authentication).authenticate(key);
        return key;
    }

    /**
     * 声明站点属于这个普通用户。管理员不需要。
     */
    protected void owns(CurrentUser caller, long siteId) {
        willReturn(true).given(sites).isOwner(siteId, caller);
    }

    /**
     * 与 GatewayApplication 的区别:只扫描接口层,不启用定时任务。
     */
    @SpringBootApplication
    static class Application {
    }
}
