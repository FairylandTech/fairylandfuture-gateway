package com.fairylandfuture.gateway.application.testkit;

import com.fairylandfuture.gateway.common.enums.ErrorCode;
import com.fairylandfuture.gateway.common.exception.DomainException;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.assertj.core.api.ThrowableAssertAlternative;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

/**
 * 断言用例违反业务规则时抛出的 DomainException。接口层由 type 决定 HTTP 状态码,code 和 details 原样返回给调用方。
 */
public final class DomainAssertions {

    private DomainAssertions() {
    }

    /**
     * call 必须抛出指定 type 和 code 的 DomainException。返回值可以接着断言 message 和 details:
     * <pre>{@code
     * assertRejected(() -> gateway.siteService.get(9), Type.NOT_FOUND, ErrorCode.SITE_NOT_FOUND)
     *         .withMessageContaining("9")
     *         .satisfies(e -> assertThat(e.getDetails()).isEmpty());
     * }</pre>
     */
    public static ThrowableAssertAlternative<DomainException> assertRejected(ThrowingCallable call,
                                                                             DomainException.Type type,
                                                                             ErrorCode code) {
        return assertThatExceptionOfType(DomainException.class).isThrownBy(call).satisfies(e -> {
            assertThat(e.getType()).as("type,message 是:%s", e.getMessage()).isEqualTo(type);
            assertThat(e.getCode()).as("code,message 是:%s", e.getMessage()).isEqualTo(code);
        });
    }
}
