package com.fairylandfuture.gateway.interfaces.rest.payload.system;

import com.fairylandfuture.gateway.application.contract.result.system.SystemStatus.AdminDomainStatus;
import com.fairylandfuture.gateway.application.contract.result.system.SystemStatus;
import com.fairylandfuture.gateway.interfaces.rest.payload.certificate.CertificateResponse;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.util.List;

/**
 * 系统状态。adminDomain 为 null 表示没有设置。
 */
@Getter
@AllArgsConstructor
public class SystemStatusResponse {

    @Schema(description = "能否连接 Kong")
    private final boolean kongReachable;
    @Schema(description = "Kong 的配置是否与数据库一致。不一致时每分钟自动修复一次")
    private final boolean inSync;
    @Schema(description = "证书签发")
    private final Acme acme;
    @Schema(description = "管理域名,没有设置时为 null")
    private final Admin adminDomain;

    public static SystemStatusResponse of(SystemStatus status) {
        AdminDomainStatus admin = status.getAdminDomain();
        return new SystemStatusResponse(status.getProxy().isReachable(), status.getProxy().isInSync(),
                new Acme(status.isAcmeEnabled(), status.getAcmeDirectory()),
                admin == null ? null : new Admin(admin.getDomain(), admin.getAllow(),
                        admin.getCertificate() == null ? null : CertificateResponse.of(admin.getCertificate())));
    }

    @Getter
    @AllArgsConstructor
    public static class Acme {

        @Schema(description = "是否已同意服务条款并启用签发")
        private final boolean enabled;
        @Schema(description = "证书机构的 ACME 地址")
        private final String directory;
    }

    /**
     * certificate 为 null 表示还没有开始申请。
     */
    @Getter
    @AllArgsConstructor
    public static class Admin {

        @Schema(description = "域名")
        private final String domain;
        @Schema(description = "允许访问的 IP 或网段,为空时不限制")
        private final List<String> allow;
        @Schema(description = "证书状态,还没有开始申请时为 null")
        private final CertificateResponse certificate;
    }
}
