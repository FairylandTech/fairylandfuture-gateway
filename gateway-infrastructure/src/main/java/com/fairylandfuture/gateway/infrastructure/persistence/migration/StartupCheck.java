package com.fairylandfuture.gateway.infrastructure.persistence.migration;

/**
 * 每次启动、迁移完成后执行的检查。不通过时抛出异常,manager 停止启动,Kong 继续使用原来的配置。
 */
interface StartupCheck {

    void check();
}
