package com.fairylandfuture.gateway.infrastructure.adapter.kong;

import com.fairylandfuture.gateway.common.enums.ErrorCode;
import com.fairylandfuture.gateway.common.exception.DomainException;
import com.fairylandfuture.gateway.common.exception.ProxyRejectedException;
import com.fairylandfuture.gateway.common.exception.ProxyUnavailableException;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.json.JsonMapper;

import java.util.Map;

@Component
@RequiredArgsConstructor
class KongClient {

    /**
     * Kong 管理接口接受的最大请求体。deploy 下的 docker-compose.yml 把 Kong 的 client_max_body_size 设为 64m。
     */
    static final int MAX_BODY_BYTES = 64 * 1024 * 1024;
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final RestClient http;

    /**
     * 提交给 Kong 的请求体:包含 YAML 的 JSON 对象,UTF-8。检查大小和发送用同一份字节。
     * 超过上限时不发送,抛出 DomainException,调用方的修改随之回滚。
     */
    static byte[] requestBody(String yaml) {
        byte[] body = JSON.writeValueAsBytes(Map.of("config", yaml));
        if (body.length > MAX_BODY_BYTES) {
            throw DomainException.invalid(ErrorCode.VALIDATION_FAILED,
                    "生成的 Kong 配置过大:请求体 " + body.length + " 字节,超过上限 " + MAX_BODY_BYTES + " 字节,修改没有保存",
                    Map.of("limitBytes", MAX_BODY_BYTES, "actualBytes", body.length));
        }
        return body;
    }

    /**
     * 提交完整配置。正常返回表示 Kong 已加载。
     */
    void load(String yaml) {
        byte[] body = requestBody(yaml);
        try {
            http.post().uri("/config")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .exchange((request, response) -> {
                        HttpStatusCode status = response.getStatusCode();
                        if (status.value() == 400) {
                            // 只取 message:响应的其他字段可能带有证书私钥
                            ErrorBody error = response.bodyTo(ErrorBody.class);
                            throw new ProxyRejectedException(error == null ? "未说明原因" : error.getMessage());
                        }
                        if (!status.is2xxSuccessful()) {
                            throw new ProxyUnavailableException("Kong 返回状态码 " + status.value(), null);
                        }
                        return null;
                    });
        } catch (RestClientException e) {
            throw new ProxyUnavailableException("提交配置失败", e);
        }
    }

    /**
     * Kong 当前配置的 MD5,与提交的文本一致。配置为空时是 32 个 0。
     */
    String currentHash() {
        try {
            StatusBody body = http.get().uri("/status").retrieve().body(StatusBody.class);
            return body == null ? null : body.getConfigurationHash();
        } catch (RestClientException e) {
            throw new ProxyUnavailableException("读取状态失败", e);
        }
    }

    @Getter
    @Setter
    @JsonIgnoreProperties(ignoreUnknown = true)
    static class StatusBody {

        @JsonProperty("configuration_hash")
        private String configurationHash;
    }

    @Getter
    @Setter
    @JsonIgnoreProperties(ignoreUnknown = true)
    static class ErrorBody {

        private String message;
    }
}
