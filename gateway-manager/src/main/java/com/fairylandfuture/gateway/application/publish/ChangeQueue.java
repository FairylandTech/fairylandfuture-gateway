package com.fairylandfuture.gateway.application.publish;

import com.fairylandfuture.gateway.common.enums.ErrorCode;
import com.fairylandfuture.gateway.common.exception.DomainException;
import lombok.extern.slf4j.Slf4j;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * 影响 Kong 的修改在进程内排队,轮到自己时才开始事务、取数据库连接。manager 只运行一个实例。
 * 排队的修改不占用连接,Kong 响应慢时,查询和登录仍然能取得连接。
 */
@Slf4j
class ChangeQueue {

    /**
     * 排队的上限。加上 Kong 的读超时 15 秒,一个修改最多 45 秒返回。
     */
    static final Duration MAX_WAIT = Duration.ofSeconds(30);

    // 公平锁:按到达的顺序执行,不会有修改一直轮不到
    private final ReentrantLock lock = new ReentrantLock(true);
    private final Duration maxWait;

    ChangeQueue(Duration maxWait) {
        this.maxWait = maxWait;
    }

    /**
     * 等前面的修改都完成后执行 work。同一个线程里可以嵌套。
     * 等待超过上限或被中断时不执行,抛出 {@link DomainException.Type#UNAVAILABLE}。
     */
    <T> T run(Supplier<T> work) {
        try {
            if (!lock.tryLock(maxWait.toNanos(), TimeUnit.NANOSECONDS)) {
                log.warn("等待其他修改超过 {} 秒,放弃这次修改,还有 {} 个在排队。Kong 可能响应慢",
                        maxWait.toSeconds(), waiting());
                throw unavailable("等待其他修改超过 " + maxWait.toSeconds() + " 秒,这次修改没有执行,可以稍后重试");
            }
        } catch (InterruptedException e) {
            throw interrupted();
        }
        return runLocked(work);
    }

    /**
     * 与 {@link #run} 相同,但不限等待时间。用于后台任务:没有调用方在等,放弃的代价又比等待大。
     */
    <T> T runWithoutLimit(Supplier<T> work) {
        try {
            lock.lockInterruptibly();
        } catch (InterruptedException e) {
            throw interrupted();
        }
        return runLocked(work);
    }

    /**
     * 正在排队的修改数,不包括正在执行的。
     */
    int waiting() {
        return lock.getQueueLength();
    }

    private <T> T runLocked(Supplier<T> work) {
        try {
            return work.get();
        } finally {
            lock.unlock();
        }
    }

    private DomainException interrupted() {
        Thread.currentThread().interrupt();
        return unavailable("等待其他修改时被中断,这次修改没有执行,可以稍后重试");
    }

    private DomainException unavailable(String message) {
        return DomainException.unavailable(ErrorCode.CHANGE_QUEUE_TIMEOUT, message,
                Map.of("maxWaitSeconds", maxWait.toSeconds()));
    }
}
