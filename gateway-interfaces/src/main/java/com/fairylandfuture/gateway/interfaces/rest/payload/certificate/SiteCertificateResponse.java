package com.fairylandfuture.gateway.interfaces.rest.payload.certificate;

import com.fairylandfuture.gateway.application.contract.result.certificate.SiteCertificateResult;
import com.fairylandfuture.gateway.common.enums.CertificateState;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.time.Instant;

/**
 * 跨站点查询时的一条证书状态,带有它所属的站点。state 和 lastError 的含义与 CertificateResponse 相同。
 */
@Getter
@AllArgsConstructor
public class SiteCertificateResponse {

    @Schema(description = "编号,翻页时传给 before")
    private final long id;
    @Schema(description = "所属站点的编号")
    private final long siteId;
    @Schema(description = "所属站点的名称")
    private final String siteName;
    @Schema(description = "站点所有者的用户名")
    private final String owner;
    @Schema(description = "域名")
    private final String domain;
    @Schema(description = "PENDING 等待签发,ACTIVE 有效,FAILED 从未签发成功,EXPIRED 已过期且续期没有成功")
    private final CertificateState state;
    @Schema(description = "证书的到期时间,没有证书时为 null")
    private final Instant expiresAt;
    @Schema(description = "下次申请或续期的时间,还没有开始申请时为 null")
    private final Instant nextAttemptAt;
    @Schema(description = "最近一次失败的原因。state 是 ACTIVE 时有值,表示续期失败,旧证书仍在使用。"
            + "state 是 PENDING 时有值,表示域名还没有解析到本网关")
    private final String lastError;

    public static SiteCertificateResponse of(SiteCertificateResult certificate) {
        return new SiteCertificateResponse(certificate.getId(), certificate.getSiteId(), certificate.getSiteName(),
                certificate.getOwner(), certificate.getDomain(), certificate.getState(), certificate.getExpiresAt(),
                certificate.getNextAttemptAt(), certificate.getLastError());
    }
}
