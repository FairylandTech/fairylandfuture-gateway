package com.fairylandfuture.gateway.application.contract.result.system;

import com.fairylandfuture.gateway.application.contract.result.certificate.CertificateResult;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.util.List;

/**
 * 系统状态。adminDomain 为 null 表示没有设置。
 */
@Getter
@AllArgsConstructor
public class SystemStatus {

    private final ProxyStatus proxy;
    private final boolean acmeEnabled;
    private final String acmeDirectory;
    private final AdminDomainStatus adminDomain;

    /**
     * certificate 为 null 表示还没有开始申请。
     */
    @Getter
    @AllArgsConstructor
    public static class AdminDomainStatus {

        private final String domain;
        private final List<String> allow;
        private final CertificateResult certificate;
    }
}
