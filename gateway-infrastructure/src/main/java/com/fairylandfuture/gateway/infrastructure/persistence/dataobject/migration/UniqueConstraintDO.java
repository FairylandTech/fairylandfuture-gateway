package com.fairylandfuture.gateway.infrastructure.persistence.dataobject.migration;

import lombok.Getter;
import lombok.Setter;

/**
 * 表的一个唯一约束,查询系统表的结果。columns 是按约束里的顺序、用逗号连接的列名。
 */
@Getter
@Setter
public class UniqueConstraintDO {

    private String name;
    private String columns;
    /**
     * 是否可以延迟检查。
     */
    private Boolean deferrable;
    /**
     * 是否默认在提交时才检查。
     */
    private Boolean deferred;
}
