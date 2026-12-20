package com.fairylandfuture.gateway.common.enums;

/**
 * 机器可读的错误码,出现在错误响应的 errorCode 字段里。调用方会依赖这些名称,只能增加,不能改名或删除。
 */
public enum ErrorCode {
    BAD_REQUEST,
    UNAUTHORIZED,
    FORBIDDEN,
    NOT_FOUND,
    METHOD_NOT_ALLOWED,
    UNSUPPORTED_MEDIA_TYPE,
    CONFLICT,
    VALIDATION_FAILED,
    INTERNAL_ERROR,

    SITE_NOT_FOUND,
    UPSTREAM_NOT_FOUND,
    /**
     * 域名不在这个站点里。
     */
    DOMAIN_NOT_FOUND,
    DOMAIN_INVALID,
    DOMAIN_CONFLICT,
    DOMAIN_LIMIT_EXCEEDED,
    EXTERNAL_REF_CONFLICT,

    RETRY_COOLDOWN,
    NO_FAILED_CERTIFICATE,

    STATIC_RULE_REQUIRED,
    RELEASE_NOT_FOUND,
    PACKAGE_TOO_LARGE,
    PACKAGE_INVALID,

    KONG_REJECTED,
    KONG_UNAVAILABLE,
    /**
     * 等待其他修改超过上限,这次修改没有执行。
     */
    CHANGE_QUEUE_TIMEOUT
}
