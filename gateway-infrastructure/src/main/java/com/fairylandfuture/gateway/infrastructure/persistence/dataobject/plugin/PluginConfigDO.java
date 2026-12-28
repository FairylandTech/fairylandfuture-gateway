package com.fairylandfuture.gateway.infrastructure.persistence.dataobject.plugin;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fairylandfuture.gateway.common.enums.PluginMode;
import com.fairylandfuture.gateway.common.enums.PluginScope;
import com.fairylandfuture.gateway.infrastructure.persistence.dataobject.BaseDO;
import lombok.Getter;
import lombok.Setter;

/**
 * 插件设置表。每层每个插件最多一条,由部分唯一索引保证。config 是 JSON 文本,写入时转换为 jsonb。
 */
@Getter
@Setter
@TableName("plugin_configs")
public class PluginConfigDO extends BaseDO {

    @TableField("plugin_name")
    private String pluginName;
    @TableField("scope_type")
    private PluginScope scopeType;
    @TableField("site_id")
    private Long siteId;
    @TableField("rule_id")
    private Long ruleId;
    @TableField("mode")
    private PluginMode mode;
    @TableField("config")
    private String config;
    @TableField("enforced")
    private Boolean enforced;
}
