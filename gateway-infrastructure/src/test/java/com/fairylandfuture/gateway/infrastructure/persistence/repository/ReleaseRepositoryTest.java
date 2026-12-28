package com.fairylandfuture.gateway.infrastructure.persistence.repository;

import com.fairylandfuture.gateway.domain.model.release.ReleaseDomain;
import com.fairylandfuture.gateway.domain.port.StagedRelease;
import com.fairylandfuture.gateway.infrastructure.InfrastructureTest;
import lombok.AllArgsConstructor;
import lombok.Getter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;

import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

/**
 * 发布版本的记录和站点的当前版本。文件在 FileReleaseStorageTest。
 */
class ReleaseRepositoryTest extends InfrastructureTest {

    private long first;
    private long second;

    @BeforeEach
    void createSites() {
        long web = upstream("web", "web:80");
        first = site("a.example.com", "/", web);
        second = site("b.example.com", "/", web);
    }

    @Test
    void listsReleasesOfOneSiteNewestFirst() {
        releases.add(first, 1, new Staged(10, 2, "sha-1"));
        releases.add(first, 3, new Staged(30, 4, "sha-3"));
        releases.add(first, 2, new Staged(20, 3, "sha-2"));
        releases.add(second, 1, new Staged(1, 1, "other"));

        assertThat(releases.findAll(first))
                .extracting(ReleaseDomain::getSiteId, ReleaseDomain::getNumber, ReleaseDomain::getSize,
                        ReleaseDomain::getFileCount, ReleaseDomain::getSha256, ReleaseDomain::isCurrent)
                .containsExactly(tuple(first, 3, 30L, 4, "sha-3", false), tuple(first, 2, 20L, 3, "sha-2", false),
                        tuple(first, 1, 10L, 2, "sha-1", false));
        assertThat(releases.findAll(first)).allSatisfy(release -> assertThat(release.getCreatedAt()).isNotNull());
    }

    @Test
    void marksTheCurrentRelease() {
        releases.add(first, 1, new Staged(1, 1, "a"));
        releases.add(first, 2, new Staged(1, 1, "b"));
        releases.add(second, 1, new Staged(1, 1, "c"));
        assertThat(releases.findCurrent(first)).isEmpty();

        releases.setCurrent(first, 2);
        releases.setCurrent(first, 1);

        assertThat(releases.findCurrent(first)).contains(1);
        assertThat(sites.findById(first).orElseThrow().getCurrentRelease()).isEqualTo(1);
        assertThat(releases.findAll(first)).extracting(ReleaseDomain::getNumber, ReleaseDomain::isCurrent)
                .containsExactly(tuple(2, false), tuple(1, true));
        assertThat(releases.findCurrent(second)).as("别的站点不受影响").isEmpty();
        assertThat(releases.findCurrent(second + 100)).isEmpty();
    }

    @Test
    void findsPublishedSitesInOrder() {
        assertThat(releases.findPublishedSiteIds()).isEmpty();

        releases.setCurrent(second, 1);
        assertThat(releases.findPublishedSiteIds()).containsExactly(second);
        releases.setCurrent(first, 1);
        assertThat(releases.findPublishedSiteIds()).containsExactly(first, second);
    }

    @Test
    void numberIsUniqueWithinOneSite() {
        releases.add(first, 1, new Staged(1, 1, "a"));
        releases.add(second, 1, new Staged(1, 1, "a"));

        assertThatThrownBy(() -> releases.add(first, 1, new Staged(2, 2, "b")))
                .isInstanceOf(DuplicateKeyException.class);
    }

    @Test
    void removesOneReleaseOfOneSite() {
        releases.add(first, 1, new Staged(1, 1, "a"));
        releases.add(first, 2, new Staged(1, 1, "b"));
        releases.add(second, 1, new Staged(1, 1, "c"));

        releases.remove(first, 1);

        assertThat(releases.findAll(first)).extracting(ReleaseDomain::getNumber).containsExactly(2);
        assertThat(releases.findAll(second)).hasSize(1);
    }

    @Test
    void removingSiteRemovesItsReleases() {
        releases.add(first, 1, new Staged(1, 1, "a"));
        releases.add(second, 1, new Staged(1, 1, "b"));

        sites.remove(first);

        assertThat(count("releases")).isOne();
    }

    /**
     * 同时上传时,版本号要在锁住站点之后计算,否则会算出相同的号。
     */
    @Test
    void lockingSiteMakesOthersWaitUntilTheTransactionEnds() throws Exception {
        try (var pool = Executors.newFixedThreadPool(2)) {
            Future<Boolean> waiting = transaction.execute(status -> {
                assertThat(releases.lockSite(first)).isTrue();
                Future<Boolean> other = pool.submit(() -> transaction.execute(inner -> releases.lockSite(first)));
                assertThatThrownBy(() -> other.get(500, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
                assertThat(pool.submit(() -> transaction.execute(inner -> releases.lockSite(second))))
                        .as("其他站点不用等").succeedsWithin(5, TimeUnit.SECONDS);
                return other;
            });
            assertThat(waiting.get(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void cannotLockMissingSite() {
        assertThat(releases.lockSite(second + 100)).isFalse();
    }

    @Getter
    @AllArgsConstructor
    private static final class Staged implements StagedRelease {

        private final long size;
        private final int fileCount;
        private final String sha256;

        @Override
        public void close() {
            // 没有文件
        }
    }
}
