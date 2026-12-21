package com.fairylandfuture.gateway.application.service;

import com.fairylandfuture.gateway.application.contract.result.system.SystemStatus.AdminDomainStatus;
import com.fairylandfuture.gateway.application.contract.result.system.SystemStatus;
import com.fairylandfuture.gateway.application.publish.ConfigPublisher;
import com.fairylandfuture.gateway.domain.model.site.valueobject.AdminHost;
import com.fairylandfuture.gateway.domain.port.CertificateAuthority;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * 汇总 Kong、证书签发和管理域名的状态。
 */
@Service
@RequiredArgsConstructor
public class SystemServiceApplication {

    private final ConfigPublisher publisher;
    private final CertificateServiceApplication certificates;
    private final AdminHost adminDomain;
    private final CertificateAuthority authority;

    public SystemStatus status() {
        AdminDomainStatus admin = adminDomain.getName()
                .map(name -> new AdminDomainStatus(name.getValue(), adminDomain.getAllow(),
                        certificates.findAdminDomainStatus().orElse(null)))
                .orElse(null);
        return new SystemStatus(publisher.status(), authority.termsAgreed(), authority.directory(), admin);
    }
}
