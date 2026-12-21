package com.fairylandfuture.gateway.interfaces.web;

import com.fairylandfuture.gateway.IntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpMethod;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.zip.GZIPInputStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 响应的压缩由 Tomcat 完成,MockMvc 不经过它,需要启动真实的 Tomcat。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class CompressionTest extends IntegrationTest {

    @LocalServerPort
    private int port;

    @Test
    void compressesLargeJsonWhenAsked() throws IOException, InterruptedException {
        createUpstream("web", "web:80");
        String domains = IntStream.range(0, 200).mapToObj(i -> "\"site-" + i + ".example.com\"")
                .collect(Collectors.joining(","));
        assertThat(call(HttpMethod.POST, "/api/v1/sites", """
                {"name":"很多域名","domains":[%s],"rules":[{"path":"/","type":"PROXY","upstream":"web"}]}"""
                .formatted(domains))).hasStatus(201);

        try (HttpClient http = HttpClient.newHttpClient()) {
            HttpResponse<byte[]> gzip = http.send(request("/api/v1/sites").header("Accept-Encoding", "gzip").build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            assertThat(gzip.statusCode()).isEqualTo(200);
            assertThat(gzip.headers().firstValue("Content-Encoding")).hasValue("gzip");
            String body;
            try (var in = new GZIPInputStream(new ByteArrayInputStream(gzip.body()))) {
                body = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
            assertThat(body).contains("\"site-199.example.com\"");
            assertThat(gzip.body().length).isLessThan(body.length() / 3);

            HttpResponse<String> plain = http.send(request("/api/v1/sites").build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(plain.headers().firstValue("Content-Encoding")).as("没有要求时不压缩").isEmpty();
            assertThat(plain.body()).contains("\"site-199.example.com\"");

            HttpResponse<String> small = http.send(request("/api/v1/me").header("Accept-Encoding", "gzip").build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(small.headers().firstValue("Content-Encoding")).as("小的响应不压缩").isEmpty();
        }
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).header("Authorization", "Bearer " + KEY);
    }
}
