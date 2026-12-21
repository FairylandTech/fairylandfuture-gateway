package com.fairylandfuture.gateway.application.contract.result.upstream;

import com.fairylandfuture.gateway.domain.model.upstream.UpstreamDomain;
import com.fairylandfuture.gateway.domain.model.upstream.valueobject.Target;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.util.List;

/**
 * 后端。targets 的格式是“主机:端口”。
 */
@Getter
@AllArgsConstructor
public class UpstreamResult {

    private final long id;
    private final String name;
    private final List<String> targets;

    public static UpstreamResult of(UpstreamDomain upstream) {
        return new UpstreamResult(upstream.getId(), upstream.getName(),
                upstream.getTargets().stream().map(Target::toString).toList());
    }
}
