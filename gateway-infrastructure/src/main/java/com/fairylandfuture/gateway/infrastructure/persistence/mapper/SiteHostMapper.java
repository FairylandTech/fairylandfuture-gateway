package com.fairylandfuture.gateway.infrastructure.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.fairylandfuture.gateway.infrastructure.persistence.dataobject.site.SiteHostDO;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

public interface SiteHostMapper extends BaseMapper<SiteHostDO> {

    @Select("""
            select d.* from site_domains d join sites s on s.id = d.site_id
            where s.owner_id = #{ownerId}
            order by d.site_id, d.position""")
    List<SiteHostDO> selectByOwner(long ownerId);

    /**
     * 按数组的顺序保存,从 first 开始编号。域名已存在时只更新顺序。调用前要确认它们没有被其他站点使用。
     */
    @Insert("""
            insert into site_domains (domain, site_id, position)
            select domain, #{siteId}, #{first} + number - 1
            from unnest(#{domains,typeHandler=org.apache.ibatis.type.ArrayTypeHandler}::text[])
                with ordinality as t (domain, number)
            on conflict (domain) do update set position = excluded.position, updated_at = now()""")
    void upsertAll(@Param("siteId") long siteId, @Param("first") int first, @Param("domains") String[] domains);

    /**
     * 站点下一个域名的顺序。
     */
    @Select("select coalesce(max(position) + 1, 0) from site_domains where site_id = #{siteId}")
    int selectNextPosition(long siteId);

    /**
     * 只修改所属的站点,不删除记录,否则证书会被一起删除。
     */
    @Update("""
            update site_domains d set site_id = #{to}, position = #{first} + number - 1, updated_at = now()
            from unnest(#{domains,typeHandler=org.apache.ibatis.type.ArrayTypeHandler}::text[])
                with ordinality as t (domain, number)
            where d.domain = t.domain and d.site_id = #{from}""")
    void move(@Param("from") long from, @Param("to") long to, @Param("first") int first,
              @Param("domains") String[] domains);
}
