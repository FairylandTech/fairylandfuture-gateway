package com.fairylandfuture.gateway.domain.repository;

import com.fairylandfuture.gateway.domain.model.plugin.PluginConfigDomain;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.PluginTarget;

import java.util.List;
import java.util.Optional;

/**
 * 插件设置。读取时已转换并校验过,数据库里的设置无效时抛出 IllegalStateException。
 */
public interface PluginRepository {

    List<PluginConfigDomain> findAll();

    List<PluginConfigDomain> findGlobal();

    /**
     * 站点和它的规则上的设置,不包括全局。
     */
    List<PluginConfigDomain> findBySite(long siteId);

    /**
     * 该用户全部站点和规则上的设置,不包括全局。
     */
    List<PluginConfigDomain> findByOwner(long ownerId);

    Optional<PluginConfigDomain> find(PluginTarget target, String pluginName);

    /**
     * 新增,或替换这一层同名插件的设置。
     */
    void save(PluginConfigDomain config);

    /**
     * 返回是否删除了设置。
     */
    boolean delete(PluginTarget target, String pluginName);
}
