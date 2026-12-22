package com.fairylandfuture.gateway;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * application.yml 里的默认值。各层的测试自己给出设置,读不到这个文件。
 */
class DefaultSettingsTest extends IntegrationTest {

    /**
     * 网关自己的容器不能登记为后端,包括带容器名前缀的写法。名单在 gateway.reserved-hosts。
     */
    @Test
    void gatewayContainersCannotBeUsedAsUpstream() {
        for (String host : new String[]{"kong", "manager", "static", "postgres", "admin-web",
                "fairylandfuture-gateway-kong", "fairylandfuture-gateway-admin-web"}) {
            assertThat(createUpstream("a", host + ":8080")).as(host).hasStatus(422);
        }
    }
}
