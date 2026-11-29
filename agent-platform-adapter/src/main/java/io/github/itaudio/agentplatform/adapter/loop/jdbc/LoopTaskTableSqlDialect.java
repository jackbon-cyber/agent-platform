package io.github.itaudio.agentplatform.adapter.loop.jdbc;

/**
 * 闭环任务表的 SQL 方言 —— 让同一套持久化语义能在<b>另一个真实 SQL 引擎</b>上被完整执行。
 *
 * <p><b>它是什么</b>：把 PostgreSQL 专属的 {@code ON CONFLICT ... DO UPDATE}
 * 替换成 H2 能表达的等价物。
 *
 * <p><b>它不是什么</b>：<b>不是</b> PostgreSQL 的等价实现。
 * 本方言覆盖的是<b>持久化语义</b>（追加式记录、当前状态派生、
 * 版本绑定可更新、租户隔离）—— 这些与具体引擎无关。
 * PostgreSQL 专属的 {@code ON CONFLICT} 语法与迁移脚本
 * 由 {@code JdbcLoopTaskTableAdapterIntegrationTest}（真实 PostgreSQL）覆盖。
 *
 * <p><b>为什么需要它</b>：若只用真实 PostgreSQL 跑契约，
 * 本机拉不到镜像时整类跳过 ——
 * 结果「契约是否被满足」这件事<b>没有答案</b>，而不是「答案是通过」。
 * 方言让契约断言在任意机器上都能<b>真跑</b>。
 */
public interface LoopTaskTableSqlDialect {

    /**
     * 返回「写入或更新版本绑定」的语句。
     *
     * @param tableName 表名
     * @return 可直接执行的 SQL 语句
     */
    String upsertVersionBinding(String tableName);

    /**
     * 返回「确保任务项存在」的语句。
     *
     * @param tableName 表名
     * @return 可直接执行的 SQL 语句
     */
    String ensureTaskExists(String tableName);

    /**
     * 返回「读取当前状态」的语句。
     *
     * @param tableName 表名
     * @return 可直接执行的 SQL 语句
     */
    String selectCurrentState(String tableName);

    /**
     * PostgreSQL 方言 —— 生产实现所用的方言。
     *
     * <p>使用 {@code ON CONFLICT ... DO UPDATE} 与
     * {@code ON CONFLICT DO NOTHING} —— 它们是 PostgreSQL 的原生语法，
     * 且能让「并发下由唯一约束裁决」这一语义落在数据库上。
     */
    final class PostgreSql implements LoopTaskTableSqlDialect {

        /** 方言单例 —— 无状态，可安全共享。 */
        public static final PostgreSql INSTANCE = new PostgreSql();

        private PostgreSql() {
        }

        @Override
        public String upsertVersionBinding(String tableName) {
            return """
                    INSERT INTO %s
                        (task_id, tenant_id, code_commit, target_build, deployed_build,
                         verify_env, updated_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT (task_id) DO UPDATE SET
                        code_commit = EXCLUDED.code_commit,
                        target_build = EXCLUDED.target_build,
                        deployed_build = EXCLUDED.deployed_build,
                        verify_env = EXCLUDED.verify_env,
                        updated_at = EXCLUDED.updated_at
                    """.formatted(tableName);
        }

        @Override
        public String ensureTaskExists(String tableName) {
            return """
                    INSERT INTO %s (task_id, tenant_id, title, created_at)
                    VALUES (?, ?, ?, ?)
                    ON CONFLICT (task_id) DO NOTHING
                    """.formatted(tableName);
        }

        @Override
        public String selectCurrentState(String tableName) {
            return """
                    SELECT record_id, task_id, state, role, evidence, collected_by,
                           collected_at, version_binding, occurred_at
                    FROM %s
                    WHERE task_id = ? AND tenant_id = ?
                    ORDER BY occurred_at DESC, record_id DESC
                    LIMIT 1
                    """.formatted(tableName);
        }
    }

    /**
     * H2 方言 —— 让契约断言在无 Docker 的机器上真跑。
     *
     * <p>H2 支持 {@code MERGE INTO ... KEY (task_id) ...}，
     * 语义与 {@code ON CONFLICT ... DO UPDATE} 等价：
     * 键存在则更新，不存在则插入。
     */
    final class H2 implements LoopTaskTableSqlDialect {

        /** 方言单例 —— 无状态，可安全共享。 */
        public static final H2 INSTANCE = new H2();

        private H2() {
        }

        @Override
        public String upsertVersionBinding(String tableName) {
            return """
                    MERGE INTO %s (task_id, tenant_id, code_commit, target_build,
                                   deployed_build, verify_env, updated_at)
                    KEY (task_id)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    """.formatted(tableName);
        }

        @Override
        public String ensureTaskExists(String tableName) {
            return """
                    MERGE INTO %s (task_id, tenant_id, title, created_at)
                    KEY (task_id)
                    VALUES (?, ?, ?, ?)
                    """.formatted(tableName);
        }

        @Override
        public String selectCurrentState(String tableName) {
            return """
                    SELECT record_id, task_id, state, role, evidence, collected_by,
                           collected_at, version_binding, occurred_at
                    FROM %s
                    WHERE task_id = ? AND tenant_id = ?
                    ORDER BY occurred_at DESC, record_id DESC
                    LIMIT 1
                    """.formatted(tableName);
        }
    }
}
