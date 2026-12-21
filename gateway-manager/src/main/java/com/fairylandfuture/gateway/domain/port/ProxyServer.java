package com.fairylandfuture.gateway.domain.port;

import com.fairylandfuture.gateway.common.exception.ProxyFileException;
import com.fairylandfuture.gateway.common.exception.ProxyRejectedException;
import com.fairylandfuture.gateway.common.exception.ProxyUnavailableException;
import com.fairylandfuture.gateway.domain.model.proxy.valueobject.ProxyConfiguration;

/**
 * 处理访客流量的代理服务器。无法连接时抛出 {@link ProxyUnavailableException}。
 */
public interface ProxyServer {

    /**
     * 让完整配置生效,并保存到本地供代理服务器重启时使用。
     *
     * @throws ProxyRejectedException 配置没有通过校验,旧配置继续生效
     * @throws ProxyFileException     配置已经生效,但没能保存到本地
     */
    void apply(ProxyConfiguration configuration);

    /**
     * 与代理服务器的当前配置比对,不一致时重新下发。本地保存的配置不一致时重新写入。异常与 {@link #apply} 相同。
     */
    void reconcile(ProxyConfiguration configuration);

    boolean isInSync(ProxyConfiguration configuration);

    /**
     * 检查完整配置能否提交给代理服务器,例如大小是否超过上限,不发送。不能提交时抛出 DomainException。
     */
    void check(ProxyConfiguration configuration);
}
