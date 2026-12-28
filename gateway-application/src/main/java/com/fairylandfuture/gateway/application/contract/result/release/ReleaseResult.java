package com.fairylandfuture.gateway.application.contract.result.release;

import com.fairylandfuture.gateway.domain.model.release.ReleaseDomain;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.time.Instant;

/**
 * 静态文件的一个版本。size 是解压后的总字节数,sha256 是上传的 zip 的校验值。
 */
@Getter
@AllArgsConstructor
public class ReleaseResult {

    private final int number;
    private final long size;
    private final int fileCount;
    private final String sha256;
    private final boolean current;
    private final Instant createdAt;

    public static ReleaseResult of(ReleaseDomain release) {
        return new ReleaseResult(release.getNumber(), release.getSize(), release.getFileCount(),
                release.getSha256(), release.isCurrent(), release.getCreatedAt());
    }
}
