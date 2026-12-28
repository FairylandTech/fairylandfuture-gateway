package com.fairylandfuture.gateway.infrastructure.persistence.dataobject.upstream;

import lombok.Getter;
import lombok.Setter;

/**
 * 后端的搜索结果。没有地址匹配时,matchedTarget 为 null。
 */
@Getter
@Setter
public class UpstreamSearchDO {

    private Long id;
    private String name;
    private String matchedTarget;
}
