package com.fairylandfuture.gateway.infrastructure.adapter.kong;

import com.fairylandfuture.gateway.domain.model.proxy.valueobject.ProxyConfiguration;

/**
 * 渲染器只在包内可见,其他包的测试通过这里生成 kong.yml 的内容。
 */
public final class KongConfigs {

    private KongConfigs() {
    }

    public static String render(ProxyConfiguration configuration) {
        return new KongConfigRenderer().render(configuration);
    }
}
