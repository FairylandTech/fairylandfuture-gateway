package com.fairylandfuture.gateway.domain.model.upstream;

import com.fairylandfuture.gateway.domain.model.upstream.valueobject.Target;
import lombok.Builder;
import lombok.Getter;

import java.time.Instant;
import java.util.List;

/**
 * 后端,聚合根。包含一个或多个地址。
 */
@Getter
@Builder
public class UpstreamDomain {

    /**
     * 保存之前为 null。
     */
    private final Long id;
    private final boolean enabled;
    private final Instant createdAt;
    private final Instant updatedAt;
    private String name;
    private List<Target> targets;

    public static UpstreamDomain create(String name, List<Target> targets) {
        return UpstreamDomain.builder().name(name).targets(targets).enabled(true).build();
    }

    public void modify(String name, List<Target> targets) {
        this.name = name;
        this.targets = targets;
    }

    /**
     * 用于操作日志。
     */
    public String describe() {
        return "后端 " + name + targets;
    }
}
