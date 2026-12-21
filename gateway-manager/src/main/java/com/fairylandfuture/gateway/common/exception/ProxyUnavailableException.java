package com.fairylandfuture.gateway.common.exception;

/**
 * 无法连接代理服务器、超时或返回了意外的结果。此时不能确定新配置有没有生效。
 */
public class ProxyUnavailableException extends RuntimeException {

    public ProxyUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
