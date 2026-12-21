package com.fairylandfuture.gateway.common.enums;

/**
 * 限流按什么计数。规则最终需要访问密钥时按密钥,否则按访客 IP。
 */
public enum RateLimitBy {
    KEY,
    IP
}
