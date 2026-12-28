package com.fairylandfuture.gateway.domain.model.release;

import lombok.Builder;
import lombok.Getter;

import java.time.Instant;

/**
 * 静态文件的一个版本。size 是解压后的总字节数,sha256 是上传的 zip 的校验值。
 */
@Getter
@Builder
public class ReleaseDomain {

    private final long id;
    private final long siteId;
    private final int number;
    private final long size;
    private final int fileCount;
    private final String sha256;
    /**
     * 是否正在使用,取自站点的 currentRelease。
     */
    private final boolean current;
    private final boolean enabled;
    private final Instant createdAt;
    private final Instant updatedAt;
}
