package com.fairylandfuture.gateway.common.enums;

/**
 * 批量添加域名时每个域名的结果。EXISTS 已在本站点,CONFLICT 不能使用(已被其他站点占用或保留),INVALID 格式不正确。
 */
public enum DomainBindStatus {
    ADDED, EXISTS, CONFLICT, INVALID
}
