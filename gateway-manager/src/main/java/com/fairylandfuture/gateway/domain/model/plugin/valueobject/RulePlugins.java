package com.fairylandfuture.gateway.domain.model.plugin.valueobject;

import com.fairylandfuture.gateway.domain.model.site.valueobject.IpAccess;

import java.util.List;
import java.util.Optional;

/**
 * 一条规则最终生效的全部插件,按插件目录的顺序,只包括适用于这条规则的插件。
 */
public final class RulePlugins {

    public static final RulePlugins NONE = new RulePlugins(List.of());

    private final List<EffectivePlugin> plugins;

    public RulePlugins(List<EffectivePlugin> plugins) {
        this.plugins = List.copyOf(plugins);
    }

    public List<EffectivePlugin> getPlugins() {
        return plugins;
    }

    public Optional<EffectivePlugin> find(String name) {
        return plugins.stream().filter(plugin -> plugin.getName().equals(name)).findFirst();
    }

    private <T extends PluginConfig> T enabled(String name, Class<T> type) {
        return find(name).filter(EffectivePlugin::isEnabled).map(plugin -> type.cast(plugin.getConfig())).orElse(null);
    }

    /**
     * 合并后的 IP 黑白名单,没有时为 {@link IpAccess#NONE}。
     */
    public IpAccess ipAccess() {
        IpRestrictionConfig config = enabled(IpRestrictionConfig.NAME, IpRestrictionConfig.class);
        return config == null ? IpAccess.NONE : IpAccess.restore(config.allowOrEmpty(), config.denyOrEmpty());
    }

    public boolean requiresKey() {
        return enabled(KeyAuthConfig.NAME, KeyAuthConfig.class) != null;
    }

    /**
     * 不限流时为 null。
     */
    public RateLimit rateLimit() {
        return enabled(RateLimit.NAME, RateLimit.class);
    }

    public CorsConfig cors() {
        return enabled(CorsConfig.NAME, CorsConfig.class);
    }

    public RequestSizeConfig requestSize() {
        return enabled(RequestSizeConfig.NAME, RequestSizeConfig.class);
    }
}
