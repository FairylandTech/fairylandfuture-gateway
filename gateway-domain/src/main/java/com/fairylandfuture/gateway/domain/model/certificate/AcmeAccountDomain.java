package com.fairylandfuture.gateway.domain.model.certificate;

import lombok.Builder;
import lombok.Getter;

import java.time.Instant;

/**
 * 在证书机构注册的账号。
 */
@Getter
@Builder
public class AcmeAccountDomain {

    /**
     * 保存之前为 null。
     */
    private final Long id;
    private final String directory;
    private final String accountUrl;
    private final String privateKey;
    private final boolean enabled;
    private final Instant createdAt;
    private final Instant updatedAt;

    public static AcmeAccountDomain create(String directory, String accountUrl, String privateKey) {
        return AcmeAccountDomain.builder().directory(directory).accountUrl(accountUrl).privateKey(privateKey)
                .enabled(true).build();
    }
}
