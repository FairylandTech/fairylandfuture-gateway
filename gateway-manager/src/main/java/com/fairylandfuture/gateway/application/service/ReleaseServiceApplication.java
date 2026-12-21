package com.fairylandfuture.gateway.application.service;

import com.fairylandfuture.gateway.application.contract.result.release.PublishedRelease;
import com.fairylandfuture.gateway.application.contract.result.release.ReleaseResult;
import com.fairylandfuture.gateway.application.port.AuditNotes;
import com.fairylandfuture.gateway.common.enums.ErrorCode;
import com.fairylandfuture.gateway.common.exception.DomainException;
import com.fairylandfuture.gateway.domain.model.release.ReleaseDomain;
import com.fairylandfuture.gateway.domain.model.site.SiteDomain;
import com.fairylandfuture.gateway.domain.port.ReleaseStorage;
import com.fairylandfuture.gateway.domain.port.StagedRelease;
import com.fairylandfuture.gateway.domain.repository.ReleaseRepository;
import com.fairylandfuture.gateway.domain.repository.SiteRepository;
import com.fairylandfuture.gateway.domain.service.RetentionPolicy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.IntSupplier;

/**
 * 发布静态文件。只切换文件,不需要修改 Kong 配置。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ReleaseServiceApplication {

    private final TransactionTemplate transaction;
    private final ReleaseRepository releases;
    private final SiteRepository sites;
    private final ReleaseStorage storage;
    private final RetentionPolicy retention;
    private final AuditNotes audit;

    public List<ReleaseResult> list(long siteId) {
        site(siteId);
        return releases.findAll(siteId).stream().map(ReleaseResult::of).toList();
    }

    /**
     * 上传并立即生效。内容与正在使用的版本相同时不新建版本,所以可以安全重试。
     */
    public PublishedRelease publish(long siteId, InputStream upload) throws IOException {
        if (!site(siteId).hasStaticRule()) {
            throw DomainException.conflict(ErrorCode.STATIC_RULE_REQUIRED,
                    "站点没有 STATIC 规则,发布后也无法访问。请先添加规则", Map.of());
        }
        // 上传和解压可能很慢,放在事务外面
        try (StagedRelease staged = storage.stage(upload)) {
            AtomicBoolean created = new AtomicBoolean();
            ReleaseDomain published = switchRelease(siteId, () -> {
                List<ReleaseDomain> existing = releases.findAll(siteId);
                Optional<ReleaseDomain> same = existing.stream().filter(release -> release.isCurrent()
                        && release.getSha256().equals(staged.getSha256())
                        && storage.exists(siteId, release.getNumber())).findFirst();
                if (same.isPresent()) {
                    return same.get().getNumber();
                }
                created.set(true);
                int number = existing.stream().mapToInt(ReleaseDomain::getNumber).max().orElse(0) + 1;
                storage.install(staged, siteId, number);
                releases.add(siteId, number, staged);
                return number;
            });
            if (!created.get()) {
                log.info("站点 {} 上传的内容与正在使用的版本 {} 相同,没有新建版本", siteId, published.getNumber());
                return new PublishedRelease(ReleaseResult.of(published), false);
            }
            log.info("站点 {} 已发布版本 {},共 {} 个文件", siteId, published.getNumber(), published.getFileCount());
            prune(siteId);
            return new PublishedRelease(ReleaseResult.of(published), true);
        }
    }

    /**
     * 切换到已有的版本,用于回滚。
     */
    public ReleaseResult activate(long siteId, int number) {
        ReleaseDomain activated = switchRelease(siteId, () -> {
            if (releases.findAll(siteId).stream().noneMatch(release -> release.getNumber() == number)) {
                throw DomainException.notFound(ErrorCode.RELEASE_NOT_FOUND, "版本不存在:" + number);
            }
            return number;
        });
        log.info("站点 {} 已切换到版本 {}", siteId, number);
        return ReleaseResult.of(activated);
    }

    /**
     * 在事务里确定版本号并切换,返回切换后的当前版本。
     */
    private ReleaseDomain switchRelease(long siteId, IntSupplier supplier) {
        try {
            return transaction.execute(status -> {
                if (!releases.lockSite(siteId)) {
                    throw DomainException.siteNotFound(siteId);
                }
                int number = supplier.getAsInt();
                releases.setCurrent(siteId, number);
                audit.note("版本 " + number);
                ReleaseDomain current = releases.findAll(siteId).stream()
                        .filter(ReleaseDomain::isCurrent).findFirst().orElseThrow();
                storage.activate(siteId, number); // 放在最后:前面的步骤失败时,对外的版本不变
                return current;
            });
        } catch (DomainException e) {
            throw e;
        } catch (RuntimeException e) {
            log.warn("站点 {} 切换版本失败,按数据库恢复", siteId);
            restore(siteId); // 提交事务失败时,链接可能已经切换
            throw e;
        }
    }

    private void prune(long siteId) {
        // 加锁后重新查询:刚才可能有人切换到了某个旧版本
        List<ReleaseDomain> old = transaction.execute(status -> {
            releases.lockSite(siteId);
            List<ReleaseDomain> removable = retention.findExpired(releases.findAll(siteId));
            removable.forEach(release -> releases.remove(siteId, release.getNumber()));
            return removable;
        });
        old.forEach(release -> storage.deleteRelease(siteId, release.getNumber()));
        if (!old.isEmpty()) {
            log.info("站点 {} 已清理旧版本 {}", siteId, old.stream().map(ReleaseDomain::getNumber).toList());
        }
    }

    /**
     * 启动时按数据库修复链接,处理切换途中断电或从备份恢复的情况。
     */
    @EventListener(ApplicationReadyEvent.class)
    public void restoreAll() {
        releases.findPublishedSiteIds().forEach(this::restore);
    }

    private void restore(long siteId) {
        try {
            transaction.executeWithoutResult(status -> {
                if (releases.lockSite(siteId)) {
                    releases.findCurrent(siteId).ifPresentOrElse(
                            number -> storage.activate(siteId, number), () -> storage.deactivate(siteId));
                }
            });
        } catch (RuntimeException e) {
            log.error("站点 {} 的文件与数据库不一致", siteId, e);
        }
    }

    private SiteDomain site(long siteId) {
        return sites.findById(siteId).orElseThrow(() -> DomainException.siteNotFound(siteId));
    }
}
