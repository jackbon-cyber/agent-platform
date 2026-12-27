package io.github.itaudio.agentplatform.adapter.alwayson.postgres;

import java.sql.SQLException;

/**
 * PostgreSQL 唯一冲突判定 —— SQLState 23505 是唯一违规标准码。
 *
 * <p><b>为什么不读异常里的约束名</b>：标准 JDBC {@link SQLException} 没有
 * PostgreSQL 专有的约束名字段；驱动之间的扩展方法并不统一，
 * 用 {@code getSQLState} 才对所有驱动成立，再回读既有事实区分具体身份。
 */
final class PgUniqueViolation {

    /** PostgreSQL unique_violation 状态码。 */
    private static final String UNIQUE_VIOLATION_SQL_STATE = "23505";

    private PgUniqueViolation() {
    }

    /**
     * 判断异常是否为唯一约束冲突。
     *
     * @param exception SQL 异常
     * @return 唯一冲突返回 {@code true}
     */
    static boolean isUniqueViolation(SQLException exception) {
        return UNIQUE_VIOLATION_SQL_STATE.equals(exception.getSQLState());
    }
}
