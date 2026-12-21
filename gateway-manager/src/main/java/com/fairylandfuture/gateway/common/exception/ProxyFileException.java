package com.fairylandfuture.gateway.common.exception;

/**
 * 代理服务器已经加载了新配置,但没能写入它重启时读取的文件,例如磁盘已满或目录没有权限。
 */
public class ProxyFileException extends RuntimeException {

    public ProxyFileException(String message, Throwable cause) {
        super(message, cause);
    }
}
