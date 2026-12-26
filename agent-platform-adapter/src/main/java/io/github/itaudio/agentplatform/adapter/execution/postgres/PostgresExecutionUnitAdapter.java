package io.github.itaudio.agentplatform.adapter.execution.postgres;

import io.github.itaudio.agentplatform.adapter.memory.pgvector.PgVectorLongTermStore;
import io.github.itaudio.agentplatform.adapter.execution.AbstractExecutionUnit;
import io.github.itaudio.agentplatform.spec.PortImplementationIds;
import io.github.itaudio.agentplatform.spi.execution.ExecutionUnitPort;
import io.github.itaudio.agentplatform.spi.execution.store.ExecutionStore;
import io.github.itaudio.agentplatform.spi.governance.TenantResolver;
import java.time.Clock;
import java.util.Optional;

/**
 * PostgreSQL 执行单元 —— 生产实现。
 *
 * <p>它本身不写 SQL：执行事实的持久化交给 {@link PgExecutionStore}，
 * 编排继承自 {@link AbstractExecutionUnit}。
 * 这样「编排序」与「存储语义」可以各自被测试。
 *
 * <p><b>不降级</b>：{@link #degraded()} 返回 {@code false}。若部署配置选了它
 * 却没有可用的数据库，应当在装配期失败，而不是静默退回内存态。
 */
public final class PostgresExecutionUnitAdapter extends AbstractExecutionUnit {

    /** 实现标识。 */
    public static final String IMPLEMENTATION_ID = PortImplementationIds.EXECUTION_UNIT_POSTGRES;

    /** 端口标识。 */
    public static final String PORT_ID = ExecutionUnitPort.PORT_ID;

    /**
     * 构造执行单元。
     *
     * @param connectionProvider 数据库连接工厂
     * @param tenantResolver     租户解析器
     * @param clock              时钟
     */
    public PostgresExecutionUnitAdapter(
            PgVectorLongTermStore.ConnectionProvider connectionProvider,
            TenantResolver tenantResolver,
            Clock clock) {
        this(new PgExecutionStore(connectionProvider, tenantResolver, clock));
    }

    /**
     * 构造执行单元 —— 显式指定存储（便于测试注入）。
     *
     * @param store 存储实现
     */
    public PostgresExecutionUnitAdapter(ExecutionStore store) {
        super(store);
    }

    @Override
    public boolean degraded() {
        return false;
    }

    /**
     * 读取底层 PostgreSQL 存储。
     *
     * @return 存储；若不是 PostgreSQL 实现则返回空
     */
    public Optional<PgExecutionStore> postgresStore() {
        return store() instanceof PgExecutionStore pg ? Optional.of(pg) : Optional.empty();
    }
}
