package com.fairylandfuture.gateway.application.contract.command;

import com.fairylandfuture.gateway.common.enums.CertificateState;
import lombok.Builder;
import lombok.Getter;

/**
 * 跨站点查询证书的条件。state 和 keyword 为 null 时不限制。
 */
@Getter
@Builder
public class CertificateQuery {

    private final CertificateState state;
    /**
     * 只查需要处理的证书。
     */
    private final boolean attention;
    /**
     * 域名里包含的内容,不区分大小写。
     */
    private final String keyword;
    /**
     * 只返回编号小于它的。
     */
    private final long before;
    private final int limit;
}
