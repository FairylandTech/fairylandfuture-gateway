package com.fairylandfuture.gateway.infrastructure.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.fairylandfuture.gateway.infrastructure.persistence.dataobject.plugin.PluginConfigDO;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

/**
 * config 列是 jsonb,写入时要转换类型,所以新增和修改用手写的语句。
 */
public interface PluginConfigMapper extends BaseMapper<PluginConfigDO> {

    @Select("""
            select p.* from plugin_configs p join sites s on s.id = p.site_id
            where s.owner_id = #{ownerId}
            order by p.id""")
    List<PluginConfigDO> selectByOwner(long ownerId);

    @Insert("""
            insert into plugin_configs (plugin_name, scope_type, site_id, rule_id, mode, config, enforced)
            values (#{pluginName}, #{scopeType}, #{siteId,jdbcType=BIGINT}, #{ruleId,jdbcType=BIGINT}, #{mode},
                    cast(#{config,jdbcType=VARCHAR} as jsonb), #{enforced})""")
    void insertConfig(PluginConfigDO config);

    @Update("""
            update plugin_configs
            set mode = #{mode}, config = cast(#{config,jdbcType=VARCHAR} as jsonb), enforced = #{enforced},
                updated_at = now()
            where id = #{id}""")
    void updateConfig(PluginConfigDO config);
}
