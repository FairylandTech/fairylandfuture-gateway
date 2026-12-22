package com.fairylandfuture.gateway.infrastructure.adapter.kong;

import com.fairylandfuture.gateway.common.support.Hashes;
import com.fairylandfuture.gateway.domain.model.proxy.valueobject.ProxyConfiguration;
import com.fairylandfuture.gateway.domain.port.ProxyServer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
class KongProxyServer implements ProxyServer {

    /**
     * 配置里没有任何内容时,Kong 的 configuration_hash 固定为 32 个 0,不是 MD5。
     */
    private static final String EMPTY_HASH = "0".repeat(32);

    private final KongConfigRenderer renderer;
    private final KongClient kong;
    private final KongConfigFile file;

    @Override
    public void apply(ProxyConfiguration configuration) {
        String yaml = renderer.render(configuration);
        kong.load(yaml);
        file.write(yaml);
    }

    @Override
    public void reconcile(ProxyConfiguration configuration) {
        String yaml = renderer.render(configuration);
        if (!isLoaded(yaml)) {
            kong.load(yaml);
            log.info("Kong 的配置与数据库不一致,已重新下发");
        }
        if (!file.contains(yaml)) {
            file.write(yaml);
            log.info("kong.yml 与数据库不一致,已重新写入");
        }
    }

    @Override
    public boolean isInSync(ProxyConfiguration configuration) {
        return isLoaded(renderer.render(configuration));
    }

    @Override
    public void check(ProxyConfiguration configuration) {
        KongClient.requestBody(renderer.render(configuration));
    }

    private boolean isLoaded(String yaml) {
        String expected = yaml.equals(KongConfigRenderer.EMPTY) ? EMPTY_HASH : Hashes.md5Hex(yaml);
        return expected.equals(kong.currentHash());
    }
}
