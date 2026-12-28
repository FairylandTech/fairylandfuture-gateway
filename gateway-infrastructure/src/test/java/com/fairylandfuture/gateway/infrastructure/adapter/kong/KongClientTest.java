package com.fairylandfuture.gateway.infrastructure.adapter.kong;

import com.fairylandfuture.gateway.common.exception.DomainException;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class KongClientTest {

    /**
     * 请求体是 {"config":"..."},按序列化后的 UTF-8 字节计算,包括 JSON 的包装和转义。
     */
    @Test
    void requestBodyIsLimitedTo64MiB() {
        String wrapper = "{\"config\":\"\"}";
        String fits = "a".repeat(KongClient.MAX_BODY_BYTES - wrapper.length());
        assertThat(KongClient.requestBody(fits)).hasSize(KongClient.MAX_BODY_BYTES);
        assertThatThrownBy(() -> KongClient.requestBody(fits + "a"))
                .isInstanceOf(DomainException.class).hasMessageContaining("超过上限 67108864 字节");
        assertThatThrownBy(() -> KongClient.requestBody("\n".repeat(KongClient.MAX_BODY_BYTES / 2)))
                .as("换行转义后是两个字节").isInstanceOf(DomainException.class);
    }
}
