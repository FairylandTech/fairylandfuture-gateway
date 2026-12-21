package com.fairylandfuture.gateway.infrastructure.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.fairylandfuture.gateway.infrastructure.persistence.dataobject.upstream.UpstreamDO;
import com.fairylandfuture.gateway.infrastructure.persistence.dataobject.upstream.UpstreamSearchDO;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

public interface UpstreamMapper extends BaseMapper<UpstreamDO> {

    @Select("""
            select distinct s.name from sites s join site_rules r on r.site_id = s.id
            where r.upstream_id = #{upstreamId} order by s.name""")
    List<String> selectSiteNamesUsing(long upstreamId);

    /**
     * 按名称和地址(主机:端口)搜索,参数和排序的规则与 SiteMapper.search 相同。只填写主机时也算完全相同。
     */
    @Select("""
            with target_hits as (
                select t.upstream_id,
                       min(case when t.host || ':' || t.port = #{keyword} or t.host = #{keyword} then 0
                                when t.host || ':' || t.port like #{prefix} then 1
                                else 2 end) as rank,
                       (array_agg(t.host || ':' || t.port order by t.position))[1] as matched_target
                from upstream_targets t
                where t.host || ':' || t.port like #{contains}
                group by t.upstream_id
            ),
            upstream_hits as (
                select u.id, h.matched_target,
                       least(coalesce(h.rank, 3),
                             case when lower(u.name) = #{keyword} then 0
                                  when u.name ilike #{prefix} then 1
                                  when u.name ilike #{contains} then 2
                                  else 3 end) as rank
                from upstreams u
                         left join target_hits h on h.upstream_id = u.id
            )
            select u.id, u.name, h.matched_target
            from upstream_hits h
                     join upstreams u on u.id = h.id
            where h.rank < 3
            order by h.rank, u.name, u.id
            limit #{limit}""")
    List<UpstreamSearchDO> search(@Param("keyword") String keyword, @Param("prefix") String prefix,
                                  @Param("contains") String contains, @Param("limit") int limit);
}
