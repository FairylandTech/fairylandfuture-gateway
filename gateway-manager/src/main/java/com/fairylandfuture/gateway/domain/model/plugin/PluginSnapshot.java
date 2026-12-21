package com.fairylandfuture.gateway.domain.model.plugin;

import com.fairylandfuture.gateway.domain.model.plugin.valueobject.PluginCatalog;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.PluginDefinition;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.PluginTarget;

import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 某一时刻的插件设置,按层级和插件名索引。不可修改,with 和 without 返回新的快照,用于预览。
 */
public final class PluginSnapshot {

    public static final PluginSnapshot EMPTY = new PluginSnapshot(Map.of());

    private final Map<String, PluginConfigDomain> records;

    private PluginSnapshot(Map<String, PluginConfigDomain> records) {
        this.records = records;
    }

    public static PluginSnapshot of(Collection<PluginConfigDomain> configs) {
        Map<String, PluginConfigDomain> records = new LinkedHashMap<>();
        configs.forEach(config -> records.put(key(config.getTarget(), config.getPluginName()), config));
        return new PluginSnapshot(records);
    }

    private static String key(PluginTarget target, String pluginName) {
        return target.getScope() + ":" + target.getSiteId() + ":" + target.getRuleId() + ":" + pluginName;
    }

    public Optional<PluginConfigDomain> find(PluginTarget target, String pluginName) {
        return Optional.ofNullable(records.get(key(target, pluginName)));
    }

    /**
     * 这一层的全部设置,按插件目录的顺序。
     */
    public List<PluginConfigDomain> findAll(PluginTarget target) {
        List<String> order = PluginCatalog.all().stream().map(PluginDefinition::getName).toList();
        return records.values().stream().filter(record -> record.getTarget().equals(target))
                .sorted(Comparator.comparingInt(record -> order.indexOf(record.getPluginName()))).toList();
    }

    public Collection<PluginConfigDomain> all() {
        return records.values();
    }

    public PluginSnapshot with(PluginConfigDomain config) {
        Map<String, PluginConfigDomain> copy = new LinkedHashMap<>(records);
        copy.put(key(config.getTarget(), config.getPluginName()), config);
        return new PluginSnapshot(copy);
    }

    public PluginSnapshot without(PluginTarget target, String pluginName) {
        Map<String, PluginConfigDomain> copy = new LinkedHashMap<>(records);
        copy.remove(key(target, pluginName));
        return new PluginSnapshot(copy);
    }
}
