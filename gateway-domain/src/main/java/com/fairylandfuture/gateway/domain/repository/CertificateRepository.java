package com.fairylandfuture.gateway.domain.repository;

import com.fairylandfuture.gateway.domain.model.certificate.valueobject.CertificateFilter;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.CertificateStatus;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.CertificateSummary;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.IssuedCertificate;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.RenewalCandidate;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.SiteCertificateStatus;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.UnconfirmedCertificate;
import com.fairylandfuture.gateway.domain.model.site.valueobject.DomainName;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * 私钥由实现加密后保存。
 */
public interface CertificateRepository {

    /**
     * 全部可用的证书,按域名排序,包括已过期但还没续期成功的。
     */
    List<IssuedCertificate> findAll();

    Optional<CertificateStatus> findStatus(String domain);

    /**
     * 站点每个域名的证书状态。站点不存在时为空列表。
     */
    List<CertificateStatus> findStatuses(long siteId);

    /**
     * 跨站点查询站点域名的证书状态,按域名记录的编号倒序。不包含管理域名的证书。
     */
    List<SiteCertificateStatus> findStatuses(CertificateFilter filter);

    /**
     * 按状态统计站点域名的证书。ownerId 为 null 时统计全部站点,否则只统计该用户的站点。不包含管理域名的证书。
     */
    CertificateSummary summarize(Long ownerId);

    /**
     * 为新绑定的域名建立记录,随后会被 {@link #findDue} 选中。adminDomain 可以为 null。
     */
    void createMissing(String adminDomain);

    /**
     * 删除以前的管理域名的证书。adminDomain 为 null 表示已取消。
     */
    void removeFormerAdminDomains(String adminDomain);

    /**
     * 需要签发或续期的域名。更换证书机构(如从测试环境换到正式环境)后,旧证书立即重新签发,
     * 但在 attemptedBefore 之后申请过的要等到下次申请时间,避免申请途中重启后连续申请。
     */
    List<String> findDue(String directory, Instant attemptedBefore);

    /**
     * 由指定证书机构签发的当前证书。
     */
    Optional<String> findChain(String domain, String directory);

    /**
     * 申请前先推迟下次时间。即使进程在申请途中反复崩溃,也不会连续请求证书机构。
     * 域名已经移除时返回 false,不用再申请。
     */
    boolean markAttempt(String domain, Instant nextAttempt);

    /**
     * 新证书在 Kong 接受之前是待确认的,原来的证书另外保留,Kong 拒绝新证书时换回来。
     * 连续失败的次数不变,到 {@link #confirmAll} 才清零。
     */
    void saveIssued(IssuedCertificate certificate, String directory, Instant expiresAt, Instant renewAt);

    /**
     * 还没有被 Kong 接受过的证书,按域名排序。
     */
    List<UnconfirmedCertificate> findUnconfirmed();

    /**
     * Kong 已经接受了当前的全部证书,不再保留被替换的证书,它们连续失败的次数清零。
     */
    void confirmAll();

    /**
     * Kong 拒绝了这个域名待确认的证书:换回原来的证书,没有时这个域名不再有证书,并记一次失败。
     */
    void rejectUnconfirmed(String domain, String error, Instant nextAttempt);

    /**
     * 连续失败的次数,用来决定下次重试等多久。证书机构没有签发、签好但被 Kong 拒绝都算失败,Kong 接受证书后清零。
     */
    int countFailures(String domain);

    void saveFailure(String domain, String error, Instant nextAttempt);

    /**
     * 域名还没有解析到本网关。不算一次失败,也不影响手动重试的间隔。
     */
    void saveWaitingForDns(String domain, String problem, Instant nextCheck);

    /**
     * 让失败的证书立即重试,返回受影响的数量。最近尝试过的不处理,避免超出证书机构的频率限制。
     * 等待域名解析的没有请求过证书机构,不受这个限制。
     */
    int retryFailed(List<String> domains, Instant lastAttemptBefore);

    List<RenewalCandidate> findRenewalCandidates(String directory, Instant checkedBefore);

    /**
     * renewAt 为 null 时保持原来的续期时间。
     */
    void saveRenewalCheck(String domain, Instant renewAt);

    /**
     * 移除域名之前调用:把其中还有效的证书另外保留,记在站点当前的所有者名下。
     */
    void retain(List<DomainName> domains);

    /**
     * 绑定域名之后调用:站点的所有者在 removedAfter 之后移除过的域名,直接使用当时保留的证书。
     */
    void reuseRetained(long siteId, Instant removedAfter);

    /**
     * 清理在 removedBefore 之前移除,或已经过期的证书,返回清理的数量。
     */
    int purgeRetained(Instant removedBefore);
}
