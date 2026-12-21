package com.fairylandfuture.gateway.infrastructure.persistence.repository;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fairylandfuture.gateway.common.enums.PluginMode;
import com.fairylandfuture.gateway.common.enums.PluginScope;
import com.fairylandfuture.gateway.common.exception.DomainException;
import com.fairylandfuture.gateway.domain.model.plugin.PluginConfigDomain;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.PluginCatalog;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.PluginConfig;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.PluginDefinition;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.PluginTarget;
import com.fairylandfuture.gateway.domain.repository.PluginRepository;
import com.fairylandfuture.gateway.infrastructure.persistence.dataobject.plugin.PluginConfigDO;
import com.fairylandfuture.gateway.infrastructure.persistence.mapper.PluginConfigMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Map;
import java.util.Optional;

@Repository
@RequiredArgsConstructor
class PluginRepositoryImpl implements PluginRepository {

    /**
     * 只转换 PluginConfig.toMap() 的结果:字符串、整数、布尔值和字符串列表。
     */
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final PluginConfigMapper configs;

    private static PluginTarget target(PluginConfigDO row) {
        return switch (row.getScopeType()) {
            case GLOBAL -> PluginTarget.global();
            case SITE -> PluginTarget.site(row.getSiteId());
            case RULE -> PluginTarget.rule(row.getSiteId(), row.getRuleId());
        };
    }

    /**
     * 数据库里的设置都应该能通过校验。不能时说明数据被改坏,或者降级到了不认识它的版本,不能跳过:
     * 跳过的话,已经生效的访问控制会悄悄消失。
     */
    private static PluginConfigDomain toDomain(PluginConfigDO row) {
        PluginTarget target = target(row);
        PluginDefinition definition = PluginCatalog.find(row.getPluginName())
                .orElseThrow(() -> invalid(row, target, "manager 不认识这个插件"));
        if (!definition.allows(target.getScope())) {
            throw invalid(row, target, "这个插件不能设置在这一层");
        }
        PluginConfig config = null;
        if (row.getMode() == PluginMode.OVERRIDE) {
            try {
                config = definition.parse(target.getScope(), read(row.getConfig()));
            } catch (DomainException | JacksonException | ClassCastException e) {
                throw invalid(row, target, e.getMessage());
            }
        }
        return PluginConfigDomain.builder().id(row.getId()).pluginName(row.getPluginName()).target(target)
                .mode(row.getMode()).config(config).enforced(row.getEnforced())
                .createdAt(row.getCreatedAt()).updatedAt(row.getUpdatedAt()).build();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> read(String json) {
        return JSON.readValue(json, Map.class);
    }

    private static IllegalStateException invalid(PluginConfigDO row, PluginTarget target, String reason) {
        return new IllegalStateException("plugin_configs 第 " + row.getId() + " 条记录无效(" + target.describe()
                + ",插件 " + row.getPluginName() + "):" + reason);
    }

    private static LambdaQueryWrapper<PluginConfigDO> at(PluginTarget target, String pluginName) {
        return Wrappers.<PluginConfigDO>lambdaQuery()
                .eq(PluginConfigDO::getScopeType, target.getScope())
                .eq(target.getSiteId() != null, PluginConfigDO::getSiteId, target.getSiteId())
                .eq(target.getRuleId() != null, PluginConfigDO::getRuleId, target.getRuleId())
                .eq(PluginConfigDO::getPluginName, pluginName);
    }

    private static List<PluginConfigDomain> toDomain(List<PluginConfigDO> rows) {
        return rows.stream().map(PluginRepositoryImpl::toDomain).toList();
    }

    @Override
    public List<PluginConfigDomain> findAll() {
        return toDomain(configs.selectList(Wrappers.<PluginConfigDO>lambdaQuery().orderByAsc(PluginConfigDO::getId)));
    }

    @Override
    public List<PluginConfigDomain> findGlobal() {
        return toDomain(configs.selectList(Wrappers.<PluginConfigDO>lambdaQuery()
                .eq(PluginConfigDO::getScopeType, PluginScope.GLOBAL).orderByAsc(PluginConfigDO::getId)));
    }

    @Override
    public List<PluginConfigDomain> findBySite(long siteId) {
        return toDomain(configs.selectList(Wrappers.<PluginConfigDO>lambdaQuery()
                .eq(PluginConfigDO::getSiteId, siteId).orderByAsc(PluginConfigDO::getId)));
    }

    @Override
    public List<PluginConfigDomain> findByOwner(long ownerId) {
        return toDomain(configs.selectByOwner(ownerId));
    }

    @Override
    public Optional<PluginConfigDomain> find(PluginTarget target, String pluginName) {
        return Optional.ofNullable(configs.selectOne(at(target, pluginName))).map(PluginRepositoryImpl::toDomain);
    }

    @Override
    public void save(PluginConfigDomain config) {
        PluginTarget target = config.getTarget();
        PluginConfigDO row = new PluginConfigDO();
        row.setPluginName(config.getPluginName());
        row.setScopeType(target.getScope());
        row.setSiteId(target.getSiteId());
        row.setRuleId(target.getRuleId());
        row.setMode(config.getMode());
        row.setConfig(config.getConfig() == null ? null : JSON.writeValueAsString(config.getConfig().toMap()));
        row.setEnforced(config.isEnforced());
        PluginConfigDO existing = configs.selectOne(at(target, config.getPluginName()));
        if (existing == null) {
            configs.insertConfig(row);
        } else {
            row.setId(existing.getId());
            configs.updateConfig(row);
        }
    }

    @Override
    public boolean delete(PluginTarget target, String pluginName) {
        return configs.delete(at(target, pluginName)) > 0;
    }
}
