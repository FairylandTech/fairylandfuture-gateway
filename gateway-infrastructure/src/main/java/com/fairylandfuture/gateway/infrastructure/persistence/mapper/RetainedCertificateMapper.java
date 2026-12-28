package com.fairylandfuture.gateway.infrastructure.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.fairylandfuture.gateway.infrastructure.persistence.dataobject.certificate.RetainedCertificateDO;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;

import java.time.Instant;

/**
 * 私钥加密时只使用了域名和主密钥,所以可以在两个表之间直接复制密文。
 */
public interface RetainedCertificateMapper extends BaseMapper<RetainedCertificateDO> {

    @Insert("""
            insert into retained_certificates (domain, owner_id, directory, chain, private_key, expires_at,
                                               next_attempt_at, renewal_checked_at)
            select c.domain, s.owner_id, c.directory, c.chain, c.private_key, c.expires_at,
                   c.next_attempt_at, c.renewal_checked_at
            from certificates c
                join site_domains d on d.domain = c.domain
                join sites s on s.id = d.site_id
            where c.domain = any (#{domains,typeHandler=org.apache.ibatis.type.ArrayTypeHandler}::text[])
              and c.expires_at > now()
            on conflict (owner_id, domain) do update
                set directory = excluded.directory, chain = excluded.chain, private_key = excluded.private_key,
                    expires_at = excluded.expires_at, next_attempt_at = excluded.next_attempt_at,
                    renewal_checked_at = excluded.renewal_checked_at, removed_at = now(), updated_at = now()""")
    void copyFromCertificates(@Param("domains") String[] domains);

    /**
     * 保留的证书可能从来没有被 Kong 接受过,放回去后同样待 Kong 确认,被拒绝时不再使用。
     */
    @Insert("""
            with reused as (
                delete from retained_certificates r using sites s, site_domains d
                where s.id = #{siteId} and d.site_id = s.id and r.owner_id = s.owner_id and r.domain = d.domain
                  and r.removed_at > #{removedAfter} and r.expires_at > now()
                  and not exists (select 1 from certificates c where c.domain = d.domain)
                returning r.*)
            insert into certificates (domain, site_domain, directory, chain, private_key, expires_at,
                                      next_attempt_at, renewal_checked_at, unconfirmed)
            select domain, domain, directory, chain, private_key, expires_at, next_attempt_at, renewal_checked_at, true
            from reused""")
    void moveToCertificates(@Param("siteId") long siteId, @Param("removedAfter") Instant removedAfter);
}
