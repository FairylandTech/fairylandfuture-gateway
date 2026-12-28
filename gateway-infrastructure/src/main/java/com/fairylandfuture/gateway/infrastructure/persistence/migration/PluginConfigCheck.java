package com.fairylandfuture.gateway.infrastructure.persistence.migration;

import com.fairylandfuture.gateway.domain.repository.PluginRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 每条插件设置的插件名都要认识,层级要允许,配置要能通过校验。不能跳过有问题的记录:跳过的话,已经生效的访问控制会悄悄消失。
 * 降级到旧版本、或者手动修改了数据库时会发生。
 */
@Slf4j
@Component
@RequiredArgsConstructor
class PluginConfigCheck implements StartupCheck {

    private final PluginRepository plugins;

    @Override
    public void check() {
        try {
            log.info("插件设置检查通过,共 {} 项", plugins.findAll().size());
        } catch (IllegalStateException e) {
            throw new IllegalStateException("插件设置检查失败,manager 停止启动,Kong 继续使用原来的配置。" + e.getMessage(), e);
        }
    }
}
