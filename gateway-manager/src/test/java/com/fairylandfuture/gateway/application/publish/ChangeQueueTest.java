package com.fairylandfuture.gateway.application.publish;

import com.fairylandfuture.gateway.common.enums.ErrorCode;
import com.fairylandfuture.gateway.common.exception.DomainException;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ChangeQueueTest {

    private final CountDownLatch running = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);

    @Test
    void givesUpAfterWaitingTooLong() throws Exception {
        ChangeQueue queue = new ChangeQueue(Duration.ofSeconds(1));
        AtomicBoolean ran = new AtomicBoolean();
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<?> slow = pool.submit(() -> queue.run(this::holdUntilReleased));
            running.await();

            long start = System.nanoTime();
            assertThatThrownBy(() -> queue.run(() -> ran.getAndSet(true)))
                    .isInstanceOfSatisfying(DomainException.class, e -> {
                        assertThat(e.getType()).isEqualTo(DomainException.Type.UNAVAILABLE);
                        assertThat(e.getCode()).isEqualTo(ErrorCode.CHANGE_QUEUE_TIMEOUT);
                        assertThat(e.getDetails()).containsEntry("maxWaitSeconds", 1L);
                    });
            assertThat(Duration.ofNanos(System.nanoTime() - start)).isGreaterThanOrEqualTo(Duration.ofSeconds(1));
            assertThat(ran).as("超时的修改不执行").isFalse();

            release.countDown();
            slow.get(5, TimeUnit.SECONDS);
        }
        assertThat(queue.run(() -> "下一个")).isEqualTo("下一个");
    }

    @Test
    void backgroundChangesWaitPastTheLimit() throws Exception {
        ChangeQueue queue = new ChangeQueue(Duration.ofSeconds(1));
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            pool.submit(() -> queue.run(this::holdUntilReleased));
            running.await();
            Future<String> background = pool.submit(() -> queue.runWithoutLimit(() -> "后台"));
            awaitWaiting(queue, 1);

            Thread.sleep(1500);
            assertThat(background).as("超过上限仍在排队").isNotDone();
            release.countDown();
            assertThat(background.get(5, TimeUnit.SECONDS)).isEqualTo("后台");
        }
    }

    @Test
    void runsWaitingChangesInArrivalOrder() throws Exception {
        ChangeQueue queue = new ChangeQueue(Duration.ofSeconds(10));
        List<Integer> order = new CopyOnWriteArrayList<>();
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            pool.submit(() -> queue.run(this::holdUntilReleased));
            running.await();
            for (int i = 0; i < 5; i++) {
                int id = i;
                pool.submit(() -> queue.run(() -> order.add(id)));
                awaitWaiting(queue, i + 1);
            }
            release.countDown();
        }
        assertThat(order).containsExactly(0, 1, 2, 3, 4);
    }

    @Test
    void releasesTheQueueWhenTheChangeFails() throws Exception {
        ChangeQueue queue = new ChangeQueue(Duration.ofSeconds(1));
        assertThatThrownBy(() -> queue.run(() -> {
            throw new IllegalStateException("修改失败");
        })).hasMessage("修改失败");

        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            assertThat(pool.submit(() -> queue.run(() -> "其他线程")).get(5, TimeUnit.SECONDS)).isEqualTo("其他线程");
        }
    }

    @Test
    void allowsNestedChangesInTheSameThread() {
        ChangeQueue queue = new ChangeQueue(Duration.ofSeconds(1));
        assertThat(queue.run(() -> queue.run(() -> "嵌套"))).isEqualTo("嵌套");
    }

    private Void holdUntilReleased() {
        running.countDown();
        try {
            release.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return null;
    }

    private static void awaitWaiting(ChangeQueue queue, int count) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (queue.waiting() < count) {
            assertThat(System.nanoTime() - deadline).as("修改没有开始排队").isNegative();
            Thread.sleep(5);
        }
    }
}
