package com.mcagora.storage;

import java.sql.Connection;
import java.sql.SQLException;

/**
 * 读查询函数：允许抛 {@link SQLException}（区别于 java.util.function.Function）。
 *
 * @param <T> 查询结果类型
 */
@FunctionalInterface
public interface SqlFunction<T> {

    T apply(Connection conn) throws SQLException;
}
