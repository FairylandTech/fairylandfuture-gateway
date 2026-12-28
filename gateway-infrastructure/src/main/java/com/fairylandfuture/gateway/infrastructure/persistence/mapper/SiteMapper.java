package com.fairylandfuture.gateway.infrastructure.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.fairylandfuture.gateway.infrastructure.persistence.dataobject.site.SiteDO;
import com.fairylandfuture.gateway.infrastructure.persistence.dataobject.site.SiteSearchDO;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

public interface SiteMapper extends BaseMapper<SiteDO> {

    String SELECT = "select s.*, u.name as owner_name from sites s join users u on u.id = s.owner_id ";

    @Select(SELECT + "order by s.id")
    List<SiteDO> selectAllWithOwner();

    @Select(SELECT + "where s.owner_id = #{ownerId} order by s.id")
    List<SiteDO> selectByOwnerWithOwner(long ownerId);

    /**
     * 按名称、外部标识和域名搜索。keyword 是小写的关键字,prefix 和 contains 是由它生成的 like 模式。
     * 先找出匹配的域名并按站点分组,再与名称、外部标识的匹配合并,每个站点取最好的一档:
     * 0 完全相同,1 开头相同,2 包含,3 没有匹配。ownerId 为 null 时搜索全部站点。
     * 不使用索引:域名受 Kong 配置大小的限制最多约 1.6 万个,全部比较一遍只要几毫秒。
     */
    @Select("""
            with domain_hits as (
                select d.site_id,
                       min(case when d.domain = #{keyword} then 0 when d.domain like #{prefix} then 1 else 2 end) as rank,
                       (array_agg(d.domain order by d.position))[1] as matched_domain,
                       count(*) as matched_domain_count
                from site_domains d
                         join sites s on s.id = d.site_id
                where d.domain like #{contains}
                  and (#{ownerId,jdbcType=BIGINT}::bigint is null or s.owner_id = #{ownerId,jdbcType=BIGINT}::bigint)
                group by d.site_id
            ),
            site_hits as (
                select s.id, h.matched_domain, coalesce(h.matched_domain_count, 0) as matched_domain_count,
                       least(coalesce(h.rank, 3),
                             case when lower(s.name) = #{keyword} or lower(s.external_ref) = #{keyword} then 0
                                  when s.name ilike #{prefix} or s.external_ref ilike #{prefix} then 1
                                  when s.name ilike #{contains} or s.external_ref ilike #{contains} then 2
                                  else 3 end) as rank
                from sites s
                         left join domain_hits h on h.site_id = s.id
                where #{ownerId,jdbcType=BIGINT}::bigint is null or s.owner_id = #{ownerId,jdbcType=BIGINT}::bigint
            )
            select s.id, s.name, u.name as owner_name, s.external_ref, h.matched_domain, h.matched_domain_count,
                   (select count(*) from site_domains d where d.site_id = s.id) as domain_count
            from site_hits h
                     join sites s on s.id = h.id
                     join users u on u.id = s.owner_id
            where h.rank < 3
            order by h.rank, s.name, s.id
            limit #{limit}""")
    List<SiteSearchDO> search(@Param("keyword") String keyword, @Param("prefix") String prefix,
                              @Param("contains") String contains, @Param("ownerId") Long ownerId,
                              @Param("limit") int limit);

    @Select(SELECT + "where s.id = #{id}")
    SiteDO selectWithOwner(long id);

    @Select("select s.name from site_domains d join sites s on s.id = d.site_id where d.domain = #{domain}")
    String selectNameByDomain(String domain);

    /**
     * 锁定该行,直到事务结束。
     */
    @Select("select id from sites where id = #{id} for update")
    Long selectIdForUpdate(long id);

    @Update("""
            update sites set name = #{name}, owner_id = #{ownerId}, force_https = #{forceHttps},
                external_ref = #{externalRef,jdbcType=VARCHAR}, updated_at = now()
            where id = #{id}""")
    void updateDefinition(SiteDO site);

    @Update("update sites set updated_at = now() where id = #{id}")
    void touch(long id);
}
