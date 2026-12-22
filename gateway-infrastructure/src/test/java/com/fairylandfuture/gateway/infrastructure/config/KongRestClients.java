package com.fairylandfuture.gateway.infrastructure.config;

import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;

/**
 * ClientConfiguration 只在包内可见,其他包的测试通过这里创建访问 Kong 的客户端,不启动 Spring。
 */
public final class KongRestClients {

    private KongRestClients() {
    }

    /**
     * 用生产的方法创建,协议版本和超时都与生产相同。
     */
    public static RestClient create(String kongAdminUrl) {
        GatewayProperties properties = new GatewayProperties();
        properties.setKongAdminUrl(URI.create(kongAdminUrl));
        return new ClientConfiguration(properties).kongRestClient(RestClient.builder());
    }

    /**
     * 只把等待响应的时间改短:生产的值是 15 秒,测试里等不起。
     */
    public static RestClient withReadTimeout(String kongAdminUrl, Duration readTimeout) {
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .build());
        factory.setReadTimeout(readTimeout);
        return create(kongAdminUrl).mutate().requestFactory(factory).build();
    }
}
