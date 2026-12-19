package com.fairylandfuture.gateway.infrastructure.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.fairylandfuture.gateway.infrastructure.persistence.dataobject.site.SiteRuleDO;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

public interface SiteRuleMapper extends BaseMapper<SiteRuleDO> {

    /**
     * siteId 为 null 时返回全部站点的规则。
     */
    @Select("""
            select r.*, u.name as upstream_name
            from site_rules r left join upstreams u on u.id = r.upstream_id
            where #{siteId,jdbcType=BIGINT}::bigint is null or r.site_id = #{siteId,jdbcType=BIGINT}::bigint
            order by r.site_id, r.position""")
    List<SiteRuleDO> selectWithUpstream(@Param("siteId") Long siteId);

    @Select("""
            select r.*, u.name as upstream_name
            from site_rules r
                     join sites s on s.id = r.site_id
                     left join upstreams u on u.id = r.upstream_id
            where s.owner_id = #{ownerId}
            order by r.site_id, r.position""")
    List<SiteRuleDO> selectWithUpstreamByOwner(long ownerId);

    /**
     * 修改一条规则的全部内容,不保留旧值:为 null 的字段写入 null,例如改为 STATIC 后的 upstream_id、取消的读超时和限流。
     * 只修改属于该站点的规则,返回修改的行数。
     */
    @Update("""
            update site_rules
            set position     = #{position},
                path         = #{path},
                type         = #{type},
                upstream_id  = #{upstreamId,jdbcType=BIGINT},
                websocket    = #{websocket},
                spa_fallback = #{spaFallback},
                require_key  = #{requireKey},
                limit_second = #{limitSecond,jdbcType=INTEGER},
                limit_minute = #{limitMinute,jdbcType=INTEGER},
                limit_hour   = #{limitHour,jdbcType=INTEGER},
                read_timeout = #{readTimeout,jdbcType=INTEGER},
                strip_prefix = #{stripPrefix},
                updated_at   = now()
            where id = #{id} and site_id = #{siteId}""")
    int updateDefinition(SiteRuleDO rule);
}
