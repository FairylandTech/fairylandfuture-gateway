package com.fairylandfuture.gateway.common.enums;

/**
 * 预览时,一个插件的变化对访客的影响。
 */
public enum ChangeImpact {
    /**
     * 限制放宽了,例如关闭鉴权、提高限额、移除黑名单地址、允许新的跨域来源。
     */
    RELAXED,
    /**
     * 无法自动判断是否放宽,例如替换白名单里的网段,需要人工核对。
     */
    REVIEW,
    /**
     * 限制更严格了。
     */
    TIGHTENED,
    /**
     * 有变化,但不涉及放宽或收紧,例如跨域预检的缓存时间。
     */
    CHANGED
}
