package com.fairylandfuture.gateway.application.contract.result.site;

import com.fairylandfuture.gateway.common.enums.DomainBindStatus;
import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * 批量添加域名时,其中一个域名的结果。input 是调用方填写的内容,domain 是规范化后的域名,格式不正确时为 null。
 * message 是没有添加的原因,添加成功时为 null。
 */
@Getter
@AllArgsConstructor
public class DomainBindResult {

    private final String input;
    private final String domain;
    private final DomainBindStatus status;
    private final String message;
}
