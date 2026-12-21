package com.fairylandfuture.gateway.domain.model.upstream.valueobject;

import lombok.AllArgsConstructor;
import lombok.Getter;

import java.util.List;

/**
 * 按关键字找到的后端。名称或任意一个地址匹配即可。
 */
@Getter
@AllArgsConstructor
public class UpstreamSearchHit {

    private final long id;
    private final String name;
    private final List<Target> targets;
    /**
     * 第一个匹配的地址,写法是“主机:端口”。没有地址匹配,只有名称匹配时为 null。
     */
    private final String matchedTarget;
}
