package com.fairylandfuture.gateway.application.testkit;

import com.fairylandfuture.gateway.application.testkit.Rows.PluginConfigRow;
import com.fairylandfuture.gateway.common.enums.PluginMode;
import com.fairylandfuture.gateway.common.enums.PluginScope;
import com.fairylandfuture.gateway.common.exception.DomainException;
import com.fairylandfuture.gateway.domain.model.plugin.PluginConfigDomain;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.PluginCatalog;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.PluginConfig;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.PluginDefinition;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.PluginTarget;
import com.fairylandfuture.gateway.domain.repository.PluginRepository;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Predicate;

final class MemoryPluginRepository implements PluginRepository {

    private final MemoryDatabase database;

    MemoryPluginRepository(MemoryDatabase database) {
        this.database = database;
    }

    private static PluginTarget target(PluginConfigRow row) {
        return switch (row.scope) {
            case GLOBAL -> PluginTarget.global();
            case SITE -> PluginTarget.site(row.siteId);
            case RULE -> PluginTarget.rule(row.siteId, row.ruleId);
        };
    }

    /**
     * 与真实实现相同:保存的是 toMap() 的内容,读取时重新校验,无效的记录抛出 IllegalStateException。
     */
    private static PluginConfigDomain toDomain(PluginConfigRow row) {
        PluginTarget target = target(row);
        PluginDefinition definition = PluginCatalog.find(row.pluginName)
                .orElseThrow(() -> invalid(row, target, "manager 不认识这个插件"));
        if (!definition.allows(target.getScope())) {
            throw invalid(row, target, "这个插件不能设置在这一层");
        }
        PluginConfig config = null;
        if (row.mode == PluginMode.OVERRIDE) {
            try {
                config = definition.parse(target.getScope(), row.config);
            } catch (DomainException | ClassCastException e) {
                throw invalid(row, target, e.getMessage());
            }
        }
        return PluginConfigDomain.builder().id(row.id).pluginName(row.pluginName).target(target).mode(row.mode)
                .config(config).enforced(row.enforced).createdAt(row.createdAt).updatedAt(row.updatedAt).build();
    }

    private static IllegalStateException invalid(PluginConfigRow row, PluginTarget target, String reason) {
        return new IllegalStateException("plugin_configs 第 " + row.id + " 条记录无效(" + target.describe()
                + ",插件 " + row.pluginName + "):" + reason);
    }

    /**
     * 与写入 jsonb 再读出来一样,得到一份与原对象无关的内容。值只有字符串、整数、布尔值和字符串列表。
     */
    private static Map<String, Object> store(PluginConfig config) {
        if (config == null) {
            return null;
        }
        Map<String, Object> stored = new LinkedHashMap<>();
        config.toMap().forEach((field, value) -> stored.put(field, value instanceof List<?> list
                ? List.copyOf(list) : value));
        return Collections.unmodifiableMap(stored);
    }

    private static Predicate<PluginConfigRow> at(PluginTarget target, String pluginName) {
        return row -> row.scope == target.getScope()
                && (target.getSiteId() == null || target.getSiteId().equals(row.siteId))
                && (target.getRuleId() == null || target.getRuleId().equals(row.ruleId))
                && row.pluginName.equals(pluginName);
    }

    private List<PluginConfigDomain> select(Predicate<PluginConfigRow> condition) {
        return database.pluginConfigs.stream().filter(condition).map(MemoryPluginRepository::toDomain).toList();
    }

    @Override
    public List<PluginConfigDomain> findAll() {
        return select(row -> true);
    }

    @Override
    public List<PluginConfigDomain> findGlobal() {
        return select(row -> row.scope == PluginScope.GLOBAL);
    }

    @Override
    public List<PluginConfigDomain> findBySite(long siteId) {
        return select(row -> Objects.equals(row.siteId, siteId));
    }

    @Override
    public List<PluginConfigDomain> findByOwner(long ownerId) {
        return select(row -> row.siteId != null && database.sites.get(row.siteId).ownerId == ownerId);
    }

    @Override
    public Optional<PluginConfigDomain> find(PluginTarget target, String pluginName) {
        return database.pluginConfigs.find(at(target, pluginName)).map(MemoryPluginRepository::toDomain);
    }

    @Override
    public void save(PluginConfigDomain config) {
        PluginTarget target = config.getTarget();
        Optional<PluginConfigRow> existing = database.pluginConfigs.find(at(target, config.getPluginName()));
        if (existing.isPresent()) {
            database.pluginConfigs.update(existing.get(), row -> {
                row.mode = config.getMode();
                row.config = store(config.getConfig());
                row.enforced = config.isEnforced();
                row.updatedAt = database.now();
            });
            return;
        }
        PluginConfigRow row = new PluginConfigRow();
        row.pluginName = config.getPluginName();
        row.scope = target.getScope();
        row.siteId = target.getSiteId();
        row.ruleId = target.getRuleId();
        row.mode = config.getMode();
        row.config = store(config.getConfig());
        row.enforced = config.isEnforced();
        database.pluginConfigs.insert(row);
    }

    @Override
    public boolean delete(PluginTarget target, String pluginName) {
        return database.pluginConfigs.delete(at(target, pluginName)) > 0;
    }
}
