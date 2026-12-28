package com.fairylandfuture.gateway.infrastructure.config;

import lombok.RequiredArgsConstructor;
import org.shredzone.acme4j.Session;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.time.Duration;

/**
 * 访问 Kong 和证书机构的客户端。
 */
@Configuration
@RequiredArgsConstructor
class ClientConfiguration {

    private final GatewayProperties properties;

    @Bean
    RestClient kongRestClient(RestClient.Builder builder) {
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(2))
                .build());
        factory.setReadTimeout(Duration.ofSeconds(15));
        return builder.requestFactory(factory).baseUrl(properties.getKongAdminUrl().toString()).build();
    }

    @Bean
    Session acmeSession() {
        Session session = new Session(properties.getAcme().getDirectory());
        session.networkSettings().setTimeout(Duration.ofSeconds(30));
        return session;
    }
}
