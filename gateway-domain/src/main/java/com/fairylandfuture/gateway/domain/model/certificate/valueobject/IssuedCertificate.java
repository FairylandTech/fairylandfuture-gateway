package com.fairylandfuture.gateway.domain.model.certificate.valueobject;

import com.fairylandfuture.gateway.common.support.Pem;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.security.cert.X509Certificate;

/**
 * 一个域名正在使用的证书。chain 和 privateKey 是 PEM 文本。
 */
@Getter
@AllArgsConstructor
public class IssuedCertificate {

    private final String domain;
    private final String chain;
    private final String privateKey;

    /**
     * 证书链里的第一张,即域名自己的证书。
     */
    public X509Certificate leaf() {
        return Pem.parseCertificate(chain);
    }

    @Override
    public String toString() {
        return "IssuedCertificate[" + domain + "]"; // 避免私钥进入日志
    }
}
