package com.fairylandfuture.gateway.domain.port;

/**
 * 数据库里提交时才检查的约束,例如交换两条规则的路径时用到的唯一约束。
 */
public interface DeferredConstraints {

    /**
     * 立即检查当前事务里的这些约束,违反时抛出异常。
     * 下发配置前必须调用:等到提交时才发现冲突的话,Kong 已经加载了新的配置,数据库却回滚了。
     */
    void check();
}
