package com.fairylandfuture.gateway.infrastructure.persistence.mapper;

import org.apache.ibatis.annotations.Select;

/**
 * 0.2.x 的访问控制:站点的 IP 黑白名单在 site_ip_rules 表,访问密钥和限流在 site_rules 的 require_key、limit_* 列。
 * 新建的数据库没有它们,只用来判断数据库是不是 0.2.x 的。
 */
public interface LegacyProtectionMapper {

    @Select("select to_regclass('site_ip_rules') is not null")
    boolean hasTable();

    /**
     * 有没有任何访问控制。表不存在时不能调用。
     */
    @Select("""
            select exists(select 1 from site_ip_rules)
                or exists(select 1 from site_rules
                          where require_key or num_nonnulls(limit_second, limit_minute, limit_hour) > 0)""")
    boolean hasAny();
}
