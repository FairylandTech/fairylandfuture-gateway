package com.fairylandfuture.gateway.interfaces.rest.payload.certificate;

import com.fairylandfuture.gateway.application.contract.result.certificate.CertificateResult;
import com.fairylandfuture.gateway.common.enums.CertificateState;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.time.Instant;

/**
 * 证书状态。续期失败但旧证书仍有效时,state 是 ACTIVE,同时 lastError 有值。
 */
@Getter
@AllArgsConstructor
public class CertificateResponse {

    @Schema(description = "域名")
    private final String domain;
    @Schema(description = "PENDING 等待签发,ACTIVE 有效,FAILED 从未签发成功,EXPIRED 已过期且续期没有成功")
    private final CertificateState state;
    @Schema(description = "证书的到期时间,没有证书时为 null")
    private final Instant expiresAt;
    @Schema(description = "下次申请或续期的时间")
    private final Instant nextAttemptAt;
    @Schema(description = "最近一次失败的原因。state 是 ACTIVE 时有值,表示续期失败,旧证书仍在使用。"
            + "state 是 PENDING 时有值,表示域名还没有解析到本网关,内容是实际的地址和期望的地址,每 5 分钟重新检查一次")
    private final String lastError;

    public static CertificateResponse of(CertificateResult status) {
        return new CertificateResponse(status.getDomain(), status.getState(), status.getExpiresAt(),
                status.getNextAttemptAt(), status.getLastError());
    }
}
