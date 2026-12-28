package com.fairylandfuture.gateway.application.service;

import com.fairylandfuture.gateway.domain.model.site.valueobject.AdminHost;
import com.fairylandfuture.gateway.domain.model.site.valueobject.DomainName;
import com.fairylandfuture.gateway.domain.repository.CertificateRepository;
import com.fairylandfuture.gateway.domain.repository.SiteRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * 启动时检查管理域名,并清理以前的管理域名留下的证书。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AdminHostInitializer implements ApplicationRunner {

    private final AdminHost adminDomain;
    private final SiteRepository sites;
    private final CertificateRepository certificates;

    @Override
    public void run(ApplicationArguments args) {
        adminDomain.getName().ifPresent(name -> {
            sites.findNameByDomain(name).ifPresent(site -> {
                throw new IllegalStateException(
                        "GATEWAY_ADMIN_DOMAIN 已被站点“" + site + "”使用,请换一个域名,或先从该站点移除:" + name);
            });
            log.info("管理域名:{},允许访问的 IP:{},{}", name,
                    adminDomain.getAllow().isEmpty() ? "不限制" : adminDomain.getAllow(),
                    adminDomain.getWebUrl().map(url -> "页面由 " + url + " 提供")
                            .orElse("没有设置管理前端(GATEWAY_WEB_URL),只开放 API 和 API 文档"));
        });
        certificates.removeFormerAdminDomains(adminDomain.getName().map(DomainName::getValue).orElse(null));
    }
}
