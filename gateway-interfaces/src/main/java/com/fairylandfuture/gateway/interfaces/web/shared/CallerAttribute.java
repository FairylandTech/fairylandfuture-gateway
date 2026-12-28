package com.fairylandfuture.gateway.interfaces.web.shared;

/**
 * 当前调用方保存在请求里的属性名,控制器用 {@code @RequestAttribute} 读取。
 */
public final class CallerAttribute {

    public static final String NAME = "caller";

    private CallerAttribute() {
    }
}
