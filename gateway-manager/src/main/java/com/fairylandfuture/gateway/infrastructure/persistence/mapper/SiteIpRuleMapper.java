package com.fairylandfuture.gateway.infrastructure.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.fairylandfuture.gateway.infrastructure.persistence.dataobject.site.SiteIpRuleDO;

/**
 * 0.2.x 的站点 IP 黑白名单。0.3.0 起改存在 plugin_configs,只在迁移时读取。
 */
public interface SiteIpRuleMapper extends BaseMapper<SiteIpRuleDO> {
}
