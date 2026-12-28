package com.fairylandfuture.gateway.infrastructure.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.fairylandfuture.gateway.infrastructure.persistence.dataobject.user.ApiKeyDO;
import com.fairylandfuture.gateway.infrastructure.persistence.dataobject.user.ValidApiKeyDO;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

public interface ApiKeyMapper extends BaseMapper<ApiKeyDO> {

    /**
     * 只返回没有过期、且用户没有停用的密钥。
     */
    @Select("""
            select k.id as key_id, k.expires_at, u.id as user_id, u.name as user_name, u.role
            from api_keys k join users u on u.id = k.user_id
            where k.hash = #{hash} and u.enabled and (k.expires_at is null or k.expires_at > now())""")
    ValidApiKeyDO selectValid(byte[] hash);

    /**
     * 每分钟最多更新一次,避免每个请求都写数据库。
     */
    @Update("""
            update api_keys set last_used_at = now()
            where id = #{id} and (last_used_at is null or last_used_at < now() - interval '1 minute')""")
    void touch(long id);
}
