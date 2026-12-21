package com.fairylandfuture.gateway.interfaces.rest.payload.release;

import com.fairylandfuture.gateway.application.contract.result.release.ReleaseResult;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.time.Instant;

/**
 * 静态文件的一个版本。size 是解压后的总字节数,sha256 是上传的 zip 的校验值。
 */
@Getter
@AllArgsConstructor
public class ReleaseResponse {

    @Schema(description = "版本号")
    private final int number;
    @Schema(description = "解压后的总字节数")
    private final long size;
    @Schema(description = "文件数量")
    private final int fileCount;
    @Schema(description = "上传的 zip 的 SHA-256 校验值")
    private final String sha256;
    @Schema(description = "是否正在使用")
    private final boolean current;
    @Schema(description = "发布时间")
    private final Instant createdAt;

    public static ReleaseResponse of(ReleaseResult release) {
        return new ReleaseResponse(release.getNumber(), release.getSize(), release.getFileCount(),
                release.getSha256(), release.isCurrent(), release.getCreatedAt());
    }
}
