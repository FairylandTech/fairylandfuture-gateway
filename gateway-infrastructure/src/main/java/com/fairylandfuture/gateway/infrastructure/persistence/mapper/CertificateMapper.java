package com.fairylandfuture.gateway.infrastructure.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.fairylandfuture.gateway.infrastructure.persistence.dataobject.certificate.CertificateDO;
import com.fairylandfuture.gateway.infrastructure.persistence.dataobject.certificate.CertificateSummaryDO;
import com.fairylandfuture.gateway.infrastructure.persistence.dataobject.certificate.SiteCertificateDO;
import org.apache.ibatis.annotations.*;

import java.time.Instant;
import java.util.List;

public interface CertificateMapper extends BaseMapper<CertificateDO> {

    @Select("""
            select d.domain, c.expires_at, c.next_attempt_at, c.last_error, c.last_attempt_at, c.waiting_dns
            from site_domains d left join certificates c on c.domain = d.domain
            where d.site_id = #{siteId} order by d.position""")
    List<CertificateDO> selectStatuses(long siteId);

    /**
     * 证书的状态,规则与 CertificateStatus.getState() 相同。还没有建立记录的域名是等待签发。
     */
    String STATE = """
            case
                when c.expires_at > now() then 'ACTIVE'
                when c.expires_at is not null then 'EXPIRED'
                when c.last_error is not null and not c.waiting_dns then 'FAILED'
                else 'PENDING'
            end
            """;

    /**
     * 站点的域名和它的证书。从域名出发,所以不包含管理域名的证书,它不属于任何站点。
     * ownerId 为 null 时是全部站点,否则只有该用户的站点。
     */
    String SITE_CERTIFICATES = """
            from site_domains d
                     join sites s on s.id = d.site_id
                     join users u on u.id = s.owner_id
                     left join certificates c on c.domain = d.domain
            where (#{ownerId,jdbcType=BIGINT}::bigint is null or s.owner_id = #{ownerId,jdbcType=BIGINT}::bigint)
            """;

    /**
     * 按域名记录的编号倒序。state、pattern 为 null 时不限制。pattern 是 like 的写法,其中的 % 和 _ 要先转义。
     * attention 为 true 时只返回签发失败、已过期,或 last_error 有值的。
     */
    @Select("""
            select d.id, d.domain, d.site_id, s.name as site_name, u.name as owner_name,
                   c.expires_at, c.next_attempt_at, c.last_error, c.last_attempt_at, c.waiting_dns
            """ + SITE_CERTIFICATES + """
              and d.id < #{before}
              and (#{state,jdbcType=VARCHAR}::text is null or #{state,jdbcType=VARCHAR}::text =
            """ + STATE + """
              )
              and (not #{attention} or c.last_error is not null or c.expires_at <= now())
              and (#{pattern,jdbcType=VARCHAR}::text is null or d.domain like #{pattern,jdbcType=VARCHAR}::text)
            order by d.id desc
            limit #{limit}""")
    List<SiteCertificateDO> selectSiteStatuses(@Param("ownerId") Long ownerId, @Param("state") String state,
                                               @Param("attention") boolean attention,
                                               @Param("pattern") String pattern,
                                               @Param("before") long before, @Param("limit") int limit);

    /**
     * 没有域名时各项都是 0。
     */
    @Select("""
            select count(*) filter (where state = 'ACTIVE')                  as active,
                   count(*) filter (where state = 'PENDING')                 as pending,
                   count(*) filter (where state = 'FAILED')                  as failed,
                   count(*) filter (where state = 'EXPIRED')                 as expired,
                   count(*) filter (where state = 'ACTIVE' and failing)      as renewal_failing,
                   count(*) filter (where state = 'PENDING' and waiting_dns) as waiting_dns
            from (select c.last_error is not null as failing, coalesce(c.waiting_dns, false) as waiting_dns,
            """ + STATE + "as state " + SITE_CERTIFICATES + ") t")
    CertificateSummaryDO selectSummary(@Param("ownerId") Long ownerId);

    /**
     * 跳过正在被移除的域名,否则外键检查会失败,影响同一轮里的其他域名。移除被撤销时,下一轮再处理。
     */
    @Insert("""
            insert into certificates (domain, site_domain)
            select d.domain, d.domain from site_domains d
            where not exists (select 1 from certificates c where c.domain = d.domain)
            for key share of d skip locked
            on conflict do nothing""")
    void insertMissing();

    @Insert("insert into certificates (domain) values (#{domain}) on conflict do nothing")
    void insertAdminDomain(String domain);

    /**
     * 管理域名的证书不属于任何站点,site_domain 为空。
     */
    @Delete("""
            delete from certificates
            where site_domain is null and domain is distinct from #{adminDomain,jdbcType=VARCHAR}::text""")
    void deleteFormerAdminDomains(@Param("adminDomain") String adminDomain);

    /**
     * 到了下次申请时间,或者证书由其他机构签发、没有失败、在 attemptedBefore 之后没有申请过。
     * 申请前 markAttempt 推迟了下次时间,但更换机构的证书不看这个时间,要另外检查上次申请的时间,
     * 否则申请途中重启后会马上再申请。
     */
    @Select("""
            select domain from certificates
            where next_attempt_at <= now()
               or (directory <> #{directory} and last_error is null
                   and (last_attempt_at is null or last_attempt_at <= #{attemptedBefore}))
            order by next_attempt_at, domain""")
    List<String> selectDue(@Param("directory") String directory, @Param("attemptedBefore") Instant attemptedBefore);

    @Update("""
            update certificates
            set last_attempt_at = now(), next_attempt_at = #{nextAttempt}, waiting_dns = false,
                last_error = case when waiting_dns then null else last_error end, updated_at = now()
            where domain = #{domain}""")
    int markAttempt(@Param("domain") String domain, @Param("nextAttempt") Instant nextAttempt);

    /**
     * 新证书在 Kong 接受之前是待确认的,原来的证书移到 previous_*。原来的证书也还没确认时,
     * 保留更早的那张已经被 Kong 接受的证书。
     * 失败次数这时不清零:Kong 还可能拒绝这张证书,清零的话每次重试都按第一次失败计算间隔,
     * 一直用最短的间隔向证书机构申请。
     */
    @Update("""
            update certificates
            set previous_directory = case when unconfirmed then previous_directory else directory end,
                previous_chain = case when unconfirmed then previous_chain else chain end,
                previous_private_key = case when unconfirmed then previous_private_key else private_key end,
                previous_expires_at = case when unconfirmed then previous_expires_at else expires_at end,
                unconfirmed = true,
                directory = #{directory}, chain = #{chain}, private_key = #{privateKey}, expires_at = #{expiresAt},
                last_error = null, next_attempt_at = #{nextAttemptAt}, renewal_checked_at = now(),
                updated_at = now()
            where domain = #{domain}""")
    void updateIssued(CertificateDO certificate);

    /**
     * Kong 已经接受,连续失败的次数从这时重新计算。
     */
    @Update("""
            update certificates
            set unconfirmed = false, previous_directory = null, previous_chain = null, previous_private_key = null,
                previous_expires_at = null, failures = 0, updated_at = now()
            where unconfirmed""")
    void confirmAll();

    /**
     * 换回原来的证书,没有原来的证书时清空,并记一次失败。
     */
    @Update("""
            update certificates
            set directory = previous_directory, chain = previous_chain, private_key = previous_private_key,
                expires_at = previous_expires_at,
                unconfirmed = false, previous_directory = null, previous_chain = null, previous_private_key = null,
                previous_expires_at = null,
                failures = failures + 1, last_error = #{error}, next_attempt_at = #{nextAttempt}, updated_at = now()
            where domain = #{domain} and unconfirmed""")
    void rejectUnconfirmed(@Param("domain") String domain, @Param("error") String error,
                           @Param("nextAttempt") Instant nextAttempt);

    @Update("""
            update certificates
            set failures = failures + 1, last_error = #{error}, next_attempt_at = #{nextAttempt}, updated_at = now()
            where domain = #{domain}""")
    void updateFailure(@Param("domain") String domain, @Param("error") String error,
                       @Param("nextAttempt") Instant nextAttempt);

    @Update("""
            update certificates
            set waiting_dns = true, last_error = #{problem}, next_attempt_at = #{nextCheck}, updated_at = now()
            where domain = #{domain}""")
    void updateWaitingDns(@Param("domain") String domain, @Param("problem") String problem,
                          @Param("nextCheck") Instant nextCheck);

    /**
     * renewAt 为 null 时保持原来的时间。
     */
    @Update("""
            update certificates
            set renewal_checked_at = now(),
                next_attempt_at = coalesce(#{renewAt,jdbcType=TIMESTAMP}::timestamptz, next_attempt_at),
                updated_at = now()
            where domain = #{domain}""")
    void updateRenewalCheck(@Param("domain") String domain, @Param("renewAt") Instant renewAt);
}
