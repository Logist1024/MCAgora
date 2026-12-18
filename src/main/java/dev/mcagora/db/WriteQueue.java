package dev.mcagora.db;

import dev.mcagora.util.Result;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

/**
 * §11.3 串行写队列：所有涉及资金/公会数据的读写都在单线程队列上顺序执行，
 * 写操作以单条 SQLite 事务包裹，任一环节失败整体回滚。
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
        exec.execute(() -> {
            try {
                future.complete(job.run(db.writeConnection()));
            } catch (Throwable t) {
                logger.severe("[queue] job failed: " + t);
                future.complete(Result.fail("error.internal"));
            }
        });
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
            if (r.ok && afterCommitPatch != null) afterCommitPatch.run();
            return r;
        });
    }

    private <T> Result<T> runInTx(Connection c, DbJob<T> job) throws Exception {
        boolean oldAuto = c.getAutoCommit();
        c.setAutoCommit(false);
        try {
            Result<T> r = job.run(c);
            if (r.ok) {
                c.commit();
            } else {
                c.rollback();
            }
            return r;
        } catch (Throwable t) {
            try { c.rollback(); } catch (SQLException e) {
                logger.severe("[queue] rollback failed: " + e);
            }
            throw t;
        } finally {
            c.setAutoCommit(oldAuto);
        }
    }

    /** 启动阶段同步等待队列任务（此时玩家命令未开放，无死锁风险）。 */
    public <T> Result<T> joinNow(DbJob<T> job) throws Exception {
        return submit(job).get(30, TimeUnit.SECONDS);
    }

    @Override
    public void close() {
        exec.shutdown();
        try {
            if (!exec.awaitTermination(10, TimeUnit.SECONDS)) {
                exec.shutdownNow();
            }
        } catch (InterruptedException e) {
            exec.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }
}
