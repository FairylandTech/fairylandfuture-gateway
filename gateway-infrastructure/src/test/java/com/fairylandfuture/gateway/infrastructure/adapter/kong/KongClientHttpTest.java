package com.fairylandfuture.gateway.infrastructure.adapter.kong;

import com.fairylandfuture.gateway.common.exception.ProxyRejectedException;
import com.fairylandfuture.gateway.common.exception.ProxyUnavailableException;
import com.fairylandfuture.gateway.infrastructure.adapter.kong.FakeKong.Mode;
import com.fairylandfuture.gateway.infrastructure.config.KongRestClients;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.web.client.RestClientException;

import java.io.IOException;
import java.net.http.HttpTimeoutException;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 客户端与 Kong 管理接口的交互:请求的格式,各种响应和故障变成哪一种异常。客户端用生产的方法创建,不启动 Spring。
 * 请求体的大小上限见 KongClientTest。
 */
class KongClientHttpTest {

    private static final String YAML = "_format_version: '3.0'\nupstreams:\n- name: up-1\n";
    private static final String PRIVATE_KEY = "-----BEGIN PRIVATE KEY-----";

    private FakeKong kong;
    private KongClient client;

    @BeforeEach
    void start() throws IOException {
        kong = new FakeKong();
        client = new KongClient(KongRestClients.create(kong.url()));
    }

    @AfterEach
    void stop() {
        kong.stop();
    }

    @Test
    void postsTheTextAsJson() {
        String yaml = "name: \"测试\"\npaths:\n- ~/v1\\.0/docs$\n";

        client.load(yaml);

        assertThat(kong.config).isEqualTo(yaml);
        assertThat(kong.contentType).isEqualTo("application/json");
        assertThat(kong.loads).isEqualTo(1);
    }

    /**
     * 拒绝的原因会返回给调用方,还会保存为证书的失败原因。Kong 的响应里,message 以外的字段可能带有证书私钥。
     */
    @Test
    void rejectionCarriesOnlyTheMessageOfKong() {
        kong.mode = Mode.REJECT;
        kong.rejection = """
                {"code":14,"name":"invalid declarative configuration",
                 "message":"declarative config is invalid: {certificates={{key=\\"invalid key\\"}}}",
                 "fields":{"certificates":[{"key":"invalid key"}]},
                 "flattened_errors":[{"entity_type":"certificate","entity":{"key":"%s"}}]}""".formatted(PRIVATE_KEY);

        assertThatThrownBy(() -> client.load(YAML))
                .isInstanceOf(ProxyRejectedException.class)
                .hasMessage("declarative config is invalid: {certificates={{key=\"invalid key\"}}}")
                .hasNoCause();
    }

    @Test
    void rejectionWithoutBodyIsStillARejection() {
        kong.mode = Mode.REJECT;
        kong.rejection = "";

        assertThatThrownBy(() -> client.load(YAML))
                .isInstanceOf(ProxyRejectedException.class).hasMessage("未说明原因");
    }

    /**
     * 只有 400 表示 Kong 检查过配置并且没有接受。其他状态码不能确定配置有没有生效,
     * 例如地址不对(404)、Kong 的请求体上限更小(413)、Kong 自己出错(5xx)。
     */
    @ParameterizedTest
    @ValueSource(ints = {404, 413, 500, 503})
    void otherStatusCodesMeanUnavailable(int status) {
        kong.mode = Mode.ERROR;
        kong.errorStatus = status;
        kong.errorBody = "{\"message\":\"" + PRIVATE_KEY + "\"}";

        assertThatThrownBy(() -> client.load(YAML))
                .isInstanceOf(ProxyUnavailableException.class)
                .hasMessageContaining(String.valueOf(status))
                .hasMessageNotContaining(PRIVATE_KEY)
                .hasNoCause();
    }

    @Test
    void unreachableKongMeansUnavailable() {
        kong.stop();

        assertThatThrownBy(() -> client.load(YAML))
                .isInstanceOf(ProxyUnavailableException.class).hasCauseInstanceOf(RestClientException.class);
        assertThatThrownBy(client::currentHash)
                .isInstanceOf(ProxyUnavailableException.class).hasCauseInstanceOf(RestClientException.class);
    }

    /**
     * 客户端不再等待之后,Kong 仍然会把配置加载完,所以超时不能当作没有生效。
     */
    @Test
    void timeoutMeansUnavailableAlthoughKongStillLoads() {
        KongClient impatient = new KongClient(KongRestClients.withReadTimeout(kong.url(), Duration.ofMillis(200)));
        kong.delay = Duration.ofMillis(600);

        assertThatThrownBy(() -> impatient.load(YAML))
                .isInstanceOf(ProxyUnavailableException.class).hasRootCauseInstanceOf(HttpTimeoutException.class);

        Awaitility.await().atMost(Duration.ofSeconds(5)).until(() -> kong.loads == 1);
        assertThat(kong.config).isEqualTo(YAML);
    }

    @Test
    void readsTheHashFromStatus() {
        kong.statusBody = """
                {"memory":{"workers_lua_vms":[]},"server":{"total_requests":3},
                 "configuration_hash":"0123456789abcdef0123456789abcdef"}""";

        assertThat(client.currentHash()).isEqualTo("0123456789abcdef0123456789abcdef");
    }

    @ParameterizedTest
    @ValueSource(ints = {404, 503})
    void failingStatusMeansUnavailable(int status) {
        kong.statusCode = status;

        assertThatThrownBy(client::currentHash)
                .isInstanceOf(ProxyUnavailableException.class).hasCauseInstanceOf(RestClientException.class);
    }
}
