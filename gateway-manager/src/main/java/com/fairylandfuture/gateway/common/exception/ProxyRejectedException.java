package com.fairylandfuture.gateway.common.exception;

/**
 * 配置没有通过代理服务器的校验。旧配置继续生效。
 */
public class ProxyRejectedException extends RuntimeException {

    public ProxyRejectedException(String message) {
        super(message);
    }
}
