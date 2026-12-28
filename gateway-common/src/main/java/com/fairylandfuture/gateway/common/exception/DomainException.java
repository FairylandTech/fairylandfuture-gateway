package com.fairylandfuture.gateway.common.exception;

import com.fairylandfuture.gateway.common.enums.ErrorCode;
import lombok.Getter;

import java.util.Map;

/**
 * 违反业务规则。message、code 和 details 会直接返回给调用方,type 由接口层转换成 HTTP 状态码。
 * details 不能透露其他用户的信息。
 */
@Getter
public class DomainException extends RuntimeException {

    private final Type type;
    private final ErrorCode code;
    /**
     * 结构化的详情,没有时为空。
     */
    private final Map<String, Object> details;

    private DomainException(Type type, ErrorCode code, String message, Map<String, Object> details) {
        super(message);
        this.type = type;
        this.code = code;
        this.details = details;
    }

    public static DomainException notFound(String message) {
        return notFound(ErrorCode.NOT_FOUND, message);
    }

    public static DomainException notFound(ErrorCode code, String message) {
        return notFound(code, message, Map.of());
    }

    public static DomainException notFound(ErrorCode code, String message, Map<String, Object> details) {
        return new DomainException(Type.NOT_FOUND, code, message, details);
    }

    public static DomainException siteNotFound(Object siteId) {
        return notFound(ErrorCode.SITE_NOT_FOUND, "站点不存在:" + siteId);
    }

    public static DomainException forbidden(String message) {
        return new DomainException(Type.FORBIDDEN, ErrorCode.FORBIDDEN, message, Map.of());
    }

    public static DomainException conflict(String message) {
        return conflict(ErrorCode.CONFLICT, message, Map.of());
    }

    public static DomainException conflict(ErrorCode code, String message, Map<String, Object> details) {
        return new DomainException(Type.CONFLICT, code, message, details);
    }

    public static DomainException invalid(String message) {
        return invalid(ErrorCode.VALIDATION_FAILED, message, Map.of());
    }

    public static DomainException invalid(ErrorCode code, String message, Map<String, Object> details) {
        return new DomainException(Type.INVALID, code, message, details);
    }

    public static DomainException tooLarge(ErrorCode code, String message, Map<String, Object> details) {
        return new DomainException(Type.TOO_LARGE, code, message, details);
    }

    /**
     * 暂时不能处理,没有做任何修改,调用方可以稍后重试。
     */
    public static DomainException unavailable(ErrorCode code, String message, Map<String, Object> details) {
        return new DomainException(Type.UNAVAILABLE, code, message, details);
    }

    public enum Type {
        NOT_FOUND, CONFLICT, FORBIDDEN, INVALID, TOO_LARGE, UNAVAILABLE
    }
}
