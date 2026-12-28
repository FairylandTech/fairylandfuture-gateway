package com.fairylandfuture.gateway.application.port;

/**
 * 为当前请求的操作日志补充说明,例如被删除的站点叫什么名字。
 */
public interface AuditNotes {

    /**
     * 说明会原样显示给管理员,不要写入密钥。
     */
    void note(String detail);
}
