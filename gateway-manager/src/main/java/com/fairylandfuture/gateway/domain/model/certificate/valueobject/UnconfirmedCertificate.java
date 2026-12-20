package com.fairylandfuture.gateway.domain.model.certificate.valueobject;

import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * 还没有被 Kong 接受过的证书,例如签好时 Kong 没有响应。Kong 拒绝它时换回 previous。
 */
@Getter
@AllArgsConstructor
public class UnconfirmedCertificate {

    private final String domain;
    /**
     * 被它替换的、Kong 接受过的证书。第一次签发或重新使用保留的证书时为 null,被拒绝后这个域名没有证书。
     */
    private final IssuedCertificate previous;

    public boolean hasPrevious() {
        return previous != null;
    }

    @Override
    public String toString() {
        return "UnconfirmedCertificate[" + domain + "]"; // 避免私钥进入日志
    }
}
