package com.fairylandfuture.gateway.application.contract.result.release;

import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * 上传 zip 的结果。created 为 false 表示内容与正在使用的版本相同,没有新建版本。
 */
@Getter
@AllArgsConstructor
public class PublishedRelease {

    private final ReleaseResult release;
    private final boolean created;
}
