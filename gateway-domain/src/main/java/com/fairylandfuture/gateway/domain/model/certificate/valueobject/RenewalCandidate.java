package com.fairylandfuture.gateway.domain.model.certificate.valueobject;

import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * 需要向证书机构查询续期时间的证书。
 */
@Getter
@AllArgsConstructor
public class RenewalCandidate {

    private final String domain;
    private final String chain;
}
