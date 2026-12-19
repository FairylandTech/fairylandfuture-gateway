package com.fairylandfuture.gateway.application.contract.shared;

import com.fairylandfuture.gateway.domain.model.plugin.valueobject.PluginTarget;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;

/**
 * 插件设置所在的位置:全局、站点或规则。接口层用它指定位置。
 */
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public final class PluginLocation {

    private final PluginTarget target;

    public static PluginLocation global() {
        return new PluginLocation(PluginTarget.global());
    }

    public static PluginLocation site(long siteId) {
        return new PluginLocation(PluginTarget.site(siteId));
    }

    public static PluginLocation rule(long siteId, long ruleId) {
        return new PluginLocation(PluginTarget.rule(siteId, ruleId));
    }

    public PluginTarget toTarget() {
        return target;
    }
}
