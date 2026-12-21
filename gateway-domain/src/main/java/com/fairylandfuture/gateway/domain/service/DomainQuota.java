package com.fairylandfuture.gateway.domain.service;

import com.fairylandfuture.gateway.common.enums.ErrorCode;
import com.fairylandfuture.gateway.common.exception.DomainException;
import lombok.AllArgsConstructor;

import java.util.Map;

/**
 * 单个站点最多绑定多少个域名。
 */
@AllArgsConstructor
public class DomainQuota {

    private final int max;

    public void check(int count) {
        if (count > max) {
            throw DomainException.invalid(ErrorCode.DOMAIN_LIMIT_EXCEEDED,
                    "一个站点最多绑定 " + max + " 个域名,这次修改后会有 " + count + " 个", Map.of("limit", max, "count", count));
        }
    }
}
