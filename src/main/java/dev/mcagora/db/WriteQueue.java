package dev.mcagora.db;

import dev.mcagora.util.Result;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

/**
 * §11.3 串行写队列：所有涉及资金/公会数据的读写都在单线程队列上顺序执行，
 * submit 仅串行执行，涉及资产的多条写入必须使用 submitTx。
 *
 * 约束（防死锁）：队列任务内禁止回调 Bukkit API；主线程不做阻塞 join，
 * 统一走 submit(...).thenAccept(→ 回主线程) 的异步续接。
 */
public final class WriteQueue implements AutoCloseable {

    /** 队列任务：在队列线程执行，拿到唯一写连接。 */
    public interface DbJob<T> {
        Result<T> run(Connection conn) throws Exception;
    }

    private final Database db;
    private final Logger logger;
    private final ExecutorService exec;
    /** 仅在写线程读取和更新。JDBC 事务状态不明时禁止后续任务（包括补偿）复用连接。 */
    private boolean unavailable;

    public WriteQueue(Database db, Logger logger) {
        this.db = db;
        this.logger = logger;
        this.exec = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "McAgora-WriteQueue");
            t.setDaemon(true);
            return t;
        });
    }

    public <T> CompletableFuture<Result<T>> submit(DbJob<T> job) {
        CompletableFuture<Result<T>> future = new CompletableFuture<>();
        try {
            exec.execute(() -> {
                try {
                    future.complete(unavailable ? Result.fail("error.uncertain") : job.run(db.writeConnection()));
                } catch (Throwable t) {
                    logger.severe("[queue] 任务失败: " + t);
                    future.complete(Result.fail(unavailable ? "error.uncertain" : "error.internal"));
                }
            });
        } catch (RejectedExecutionException closed) {
            // shutdown 与异步回调可并发；即使任务未获接收，调用方也得到可观察结果。
            future.complete(Result.fail("error.internal"));
        }
        return future;
    }

    /** 事务模板：autocommit off → job → COMMIT；失败或异常一律 ROLLBACK（§11.3）。 */
    public <T> CompletableFuture<Result<T>> submitTx(DbJob<T> job) {
        return submit(conn -> runInTx(conn, job));
    }

    /**
     * 带缓存补丁的事务模板：patch 仅在 COMMIT 成功后、且仍在队列线程内执行，
     * 保证缓存只在数据确实落库后更新（避免"缓存先行、事务回滚"的脏读）。
     */
    public <T> CompletableFuture<Result<T>> submitTx(Runnable afterCommitPatch, DbJob<T> job) {
        return submit(conn -> {
            Result<T> r = runInTx(conn, job);
            if (r.ok && afterCommitPatch != null) {
                try {
                    afterCommitPatch.run();
                } catch (Throwable e) {
                    logger.severe("[queue] 数据已提交，缓存更新失败；请停服核账并重载快照，禁止重复结算: " + e);
                }
            }
            return r;
        });
    }

    private <T> Result<T> runInTx(Connection c, DbJob<T> job) throws Exception {
        try {
            if (!c.getAutoCommit()) throw new SQLException("写连接未处于自动提交模式");
            c.setAutoCommit(false);
        } catch (SQLException e) {
            unavailable = true;
            throw e;
        }
        try {
            Result<T> result = job.run(c);
            if (result == null) throw new IllegalStateException("事务没有返回结果");
            if (result.ok) c.commit(); else c.rollback();
            return result;
        } catch (Throwable failure) {
            // 延迟外键约束可使 COMMIT 失败，但 ROLLBACK 成功；此时允许后续任务继续。
            try { c.rollback(); } catch (SQLException rollback) {
                unavailable = true;
                failure.addSuppressed(rollback);
                logger.severe("[queue] 事务结果未确认，停止使用写连接，须停服核账");
            }
            throw failure;
        } finally {
            // 若 rollback 失败，不可用 setAutoCommit(true) 隐式提交失败事务。
            restoreAutoCommit(c);
        }
    }

    private void restoreAutoCommit(Connection c) {
        if (unavailable) return;
        try {
            c.setAutoCommit(true);
        } catch (SQLException e) {
            // 事务结果已经确认，清理失败不能被调用方误判为可以重试的失败。
            unavailable = true;
            logger.severe("[queue] 无法恢复写连接，已暂停后续任务，须停服核账：" + e);
        }
    }

    /** 启动阶段同步等待队列任务（此时玩家命令未开放，无死锁风险）。 */
    public <T> Result<T> joinNow(DbJob<T> job) throws Exception {
        return submit(job).get(30, TimeUnit.SECONDS);
    }

    @Override
    public void close() {
        exec.shutdown();
        boolean interrupted = false;
        // 已受理的资产操作不能丢弃，也不能在 JDBC 仍被使用时关闭连接。
        while (!exec.isTerminated()) {
            try {
                if (!exec.awaitTermination(10, TimeUnit.SECONDS)) {
                    logger.warning("[queue] 仍在等待已受理写入完成，数据库将保持打开");
                }
            } catch (InterruptedException e) {
                interrupted = true;
            }
        }
        if (interrupted) Thread.currentThread().interrupt();
    }
}
