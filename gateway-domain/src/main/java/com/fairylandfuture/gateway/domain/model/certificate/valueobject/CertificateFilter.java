package com.fairylandfuture.gateway.domain.model.certificate.valueobject;

import com.fairylandfuture.gateway.common.enums.CertificateState;
import lombok.Builder;
import lombok.Getter;

/**
 * 跨站点查询证书的条件。为 null 的条件不限制。
 */
@Getter
@Builder
public class CertificateFilter {

    /**
     * 只查这个用户的站点。null 表示全部站点。
     */
    private final Long ownerId;
    private final CertificateState state;
    /**
     * 只查需要处理的:签发失败、已过期,或最近一次签发、续期、域名解析检查没有成功。
     */
    private final boolean attention;
    /**
     * 域名里包含的内容,已经是小写。
     */
    private final String keyword;
    /**
     * 只返回域名记录的编号小于它的。
     */
    private final long before;
    private final int limit;
}
