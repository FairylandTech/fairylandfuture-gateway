package com.fairylandfuture.gateway.application.testkit;

import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * 代替数据库事务。最外层开始时记下 {@link MemoryDatabase} 的全部内容,回调抛出异常时恢复再抛出;
 * 嵌套调用加入外层的事务。提交前检查 site_rules 上提交时才检查的约束,违反时同样回滚。
 * 事务从开始到结束一直持有数据库的锁,其他线程的仓储调用和事务等它结束后才执行。
 */
public final class MemoryTransaction extends TransactionTemplate {

    private final MemoryDatabase database;
    private final AtomicInteger begun = new AtomicInteger();
    private final AtomicInteger commits = new AtomicInteger();
    private final AtomicInteger rollbacks = new AtomicInteger();
    // 只在持有数据库的锁时读写
    private TransactionStatus current;
    private RuntimeException commitFailure;

    MemoryTransaction(MemoryDatabase database) {
        this.database = database;
    }

    @Override
    public <T> T execute(TransactionCallback<T> action) {
        database.lock();
        try {
            if (current != null) {
                return action.doInTransaction(current);
            }
            return executeOutermost(action);
        } finally {
            database.unlock();
        }
    }

    private <T> T executeOutermost(TransactionCallback<T> action) {
        Runnable restore = database.snapshot();
        current = new SimpleTransactionStatus();
        database.transactionStarted();
        begun.incrementAndGet();
        try {
            T result = action.doInTransaction(current);
            if (current.isRollbackOnly()) {
                restore.run();
                rollbacks.incrementAndGet();
                return result;
            }
            database.checkDeferredConstraints();
            if (commitFailure != null) {
                RuntimeException failure = commitFailure;
                commitFailure = null;
                throw failure;
            }
            commits.incrementAndGet();
            return result;
        } catch (RuntimeException | Error e) {
            restore.run();
            rollbacks.incrementAndGet();
            throw e;
        } finally {
            current = null;
            database.transactionEnded();
        }
    }

    /**
     * 让下一个事务在提交时失败并回滚,例如数据库连接断开。回调本身正常执行完。
     */
    public void failNextCommit(RuntimeException failure) {
        database.lock();
        try {
            commitFailure = failure;
        } finally {
            database.unlock();
        }
    }

    /**
     * 开始过的最外层事务数,包括还没有结束的。排队等待的修改还没有开始事务,不计入。
     */
    public int begun() {
        return begun.get();
    }

    public int commits() {
        return commits.get();
    }

    public int rollbacks() {
        return rollbacks.get();
    }
}
