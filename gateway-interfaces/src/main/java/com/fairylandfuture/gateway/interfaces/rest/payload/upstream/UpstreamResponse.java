package com.fairylandfuture.gateway.interfaces.rest.payload.upstream;

import com.fairylandfuture.gateway.application.contract.result.upstream.UpstreamResult;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.util.List;

/**
 * 后端。
 */
@Getter
@AllArgsConstructor
public class UpstreamResponse {

    @Schema(description = "编号")
    private final long id;
    @Schema(description = "名称")
    private final String name;
    @Schema(description = "地址,格式为 主机:端口")
    private final List<String> targets;

    public static UpstreamResponse of(UpstreamResult upstream) {
        return new UpstreamResponse(upstream.getId(), upstream.getName(), upstream.getTargets());
    }
}
