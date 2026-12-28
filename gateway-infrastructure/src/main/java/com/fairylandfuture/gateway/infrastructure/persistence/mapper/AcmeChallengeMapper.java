package com.fairylandfuture.gateway.infrastructure.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.fairylandfuture.gateway.infrastructure.persistence.dataobject.certificate.AcmeChallengeDO;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;

public interface AcmeChallengeMapper extends BaseMapper<AcmeChallengeDO> {

    @Insert("""
            insert into acme_challenges (token, key_authorization) values (#{token}, #{keyAuthorization})
            on conflict (token) do update
            set key_authorization = excluded.key_authorization, updated_at = now()""")
    void upsert(@Param("token") String token, @Param("keyAuthorization") String keyAuthorization);

    @Delete("delete from acme_challenges where created_at < now() - interval '1 day'")
    void deleteExpired();
}
