package com.fairylandfuture.gateway.infrastructure.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.fairylandfuture.gateway.infrastructure.persistence.dataobject.user.UserDO;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

public interface UserMapper extends BaseMapper<UserDO> {

    /**
     * 按用户名搜索,参数和排序的规则与 SiteMapper.search 相同。
     */
    @Select("""
            select * from users
            where name ilike #{contains}
            order by case when lower(name) = #{keyword} then 0 when name ilike #{prefix} then 1 else 2 end, name, id
            limit #{limit}""")
    List<UserDO> search(@Param("keyword") String keyword, @Param("prefix") String prefix,
                        @Param("contains") String contains, @Param("limit") int limit);
}
