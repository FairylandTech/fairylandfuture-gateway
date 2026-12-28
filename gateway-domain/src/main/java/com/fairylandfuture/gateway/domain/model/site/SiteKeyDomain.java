package com.fairylandfuture.gateway.domain.model.site;

import lombok.Builder;
import lombok.Getter;

import java.time.Instant;

/**
 * 站点访问密钥的信息。prefix 是密钥的开头几位,只用来辨认。
 * 访客用它访问需要鉴权的规则,与管理 API 的密钥无关。
 */
@Getter
@Builder
public class SiteKeyDomain {

    /**
     * 保存之前为 null。
     */
    private final Long id;
    private final long siteId;
    private final String name;
    private final String prefix;
    private final boolean enabled;
    private final Instant createdAt;
    private final Instant updatedAt;

    /**
     * 用于操作日志。
     */
    public String describe() {
        return "访问密钥 " + name + "(" + prefix + "…)";
    }
}
