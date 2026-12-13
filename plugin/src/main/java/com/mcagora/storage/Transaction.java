package com.mcagora.storage;

import java.sql.Connection;
import java.sql.SQLException;

/**
 * 写事务体：在串行队列的单工作线程内、于同一条 SQLite 事务（BEGIN/COMMIT）中执行。
 * 任一环节抛出异常即整体回滚（§11.3）。
 *
 * @param <T> 事务结果类型
 */
@FunctionalInterface
public interface Transaction<T> {

    /**
     * 在给定连接上执行事务体（框架负责 BEGIN/COMMIT/ROLLBACK，体内只写 SQL）。
     *
     * @param conn 串行写连接（不得在体外保存引用）
     * @return 事务结果
     * @throws SQLException 任一环节失败，整体回滚
     */
    T apply(Connection conn) throws SQLException;
}
