package com.mcagora.storage;

import java.util.logging.Logger;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import java.util.logging.Level;

/**
 * 串行写队列（§11.2/§11.3 的核心机制）：
 *
 * <ul>
 *   <li>单条专用写连接 + 单工作线程消费 {@link BlockingQueue}——同一时刻只有一个写事务在进行；</li>
 *   <li>每个任务被 BEGIN/COMMIT 包裹，任一环节失败整体回滚；</li>
 *   <li>主线程可 {@link #submitSync} 等待结果（命令路径，保证「扣钱+给物品」决策与落账原子一致），
 *       后台任务可 {@link #submit} 拿 {@link CompletableFuture}；</li>
 *   <li>读操作不进队列：WAL 模式下读写互不阻塞，由 {@link Database#read} 独立读连接承担。</li>
 * </ul>
 */
public final class WriteQueue {

    /** 单任务标签（审计/日志定位用）。raw=true 时不开事务（PRAGMA/备份等独占裸操作）。 */
    private record Task<T>(String label, Transaction<T> body, CompletableFuture<T> future, boolean raw) {
    }

    private final Logger logger;
    private final BlockingQueue<Task<?>> queue = new LinkedBlockingQueue<>();
    private final Connection writeConnection;
    private Thread worker;
    private volatile boolean running = true;
    private volatile SQLException lastFailure = null;

    WriteQueue(Logger logger, Connection writeConnection) {
        this.logger = logger;
        this.writeConnection = writeConnection;
    }

    /** 启动工作线程。 */
    synchronized void start() {
        worker = new Thread(this::runLoop, "MCAgora-DB-Writer");
        worker.setDaemon(true);
        worker.start();
    }

    /** 提交写事务（异步）。 */
    public <T> CompletableFuture<T> submit(String label, Transaction<T> body) {
        return enqueue(label, body, false);
    }

    /**
     * 提交独占裸操作（异步，不开事务）：PRAGMA checkpoint、备份拷贝等无法包在
     * BEGIN/COMMIT 内的操作。仍在写线程上串行执行——排队到它时此前事务均已提交。
     */
    public <T> CompletableFuture<T> submitRaw(String label, Transaction<T> body) {
        return enqueue(label, body, true);
    }

    private <T> CompletableFuture<T> enqueue(String label, Transaction<T> body, boolean raw) {
        if (!running) {
            CompletableFuture<T> f = new CompletableFuture<>();
            f.completeExceptionally(new IllegalStateException("写队列已关闭"));
            return f;
        }
        CompletableFuture<T> future = new CompletableFuture<>();
        queue.add(new Task<>(label, body, future, raw));
        return future;
    }

    /**
     * 提交写事务并同步等待结果（命令路径用）。
     * 本地 SQLite 事务毫秒级完成；60 秒超时仅为极端故障兜底，超时后任务可能仍会执行，
     * 故同时记录 SEVERE 并置 lastFailure 供上层熔断提示。
     */
    public <T> T submitSync(String label, Transaction<T> body) throws SQLException {
        try {
            return submit(label, body).get(60, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            logger.log(Level.SEVERE, "写事务超时(60s): " + label + " —— 请立即检查数据库状态");
            throw new SQLException("写事务超时: " + label, e);
        } catch (Exception e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            if (cause instanceof SQLException se) {
                throw se;
            }
            throw new SQLException("写事务失败: " + label + ": " + cause.getMessage(), cause);
        }
    }

    private void runLoop() {
        while (running || !queue.isEmpty()) {
            Task<?> task;
            try {
                task = queue.poll(250, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                continue;
            }
            if (task == null) {
                continue;
            }
            executeTask(task);
        }
    }

    @SuppressWarnings("unchecked")
    private void executeTask(Task<?> task) {
        try {
            if (task.raw()) {
                // 裸操作：autocommit 模式（无 BEGIN/COMMIT）
                writeConnection.setAutoCommit(true);
                Object result = ((Transaction<Object>) task.body()).apply(writeConnection);
                ((CompletableFuture<Object>) task.future()).complete(result);
                return;
            }
            writeConnection.setAutoCommit(false); // BEGIN
            Object result = ((Transaction<Object>) task.body()).apply(writeConnection);
            writeConnection.commit();             // COMMIT
            ((CompletableFuture<Object>) task.future()).complete(result);
        } catch (Throwable t) {
            if (!task.raw()) {
                try {
                    writeConnection.rollback();   // ROLLBACK：任一环节失败整体回滚
                } catch (SQLException re) {
                    logger.log(Level.SEVERE, "事务回滚失败: " + task.label(), re);
                }
            }
            try {
                writeConnection.setAutoCommit(true);
            } catch (SQLException ignored) {
                // 连接异常时由上层重建
            }
            if (t instanceof SQLException se) {
                lastFailure = se;
            }
            task.future().completeExceptionally(t);
            logger.log(Level.WARNING, "写任务失败" + (task.raw() ? "(raw)" : "并已回滚")
                    + ": " + task.label() + ": " + t.getMessage(), t);
        }
    }

    /**
     * 优雅关闭：停止接收新任务，将队列中剩余任务执行完毕（最多等待 timeoutSeconds）。
     */
    void shutdown(long timeoutSeconds) {
        running = false;
        if (worker == null) {
            return;
        }
        try {
            worker.join(TimeUnit.SECONDS.toMillis(timeoutSeconds));
            if (worker.isAlive()) {
                worker.interrupt();
                logger.warning("写队列关闭超时，已强制中断（可能存在未完成任务）");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** 队列中待处理任务数（监控用）。 */
    public int pendingCount() {
        return queue.size();
    }

    /** 最近一次写失败（并发压测/监控用）。 */
    public SQLException lastFailure() {
        return lastFailure;
    }

    /** 供 Database 打开连接使用。 */
    static Connection open(String url) throws SQLException {
        return DriverManager.getConnection(url);
    }
}
