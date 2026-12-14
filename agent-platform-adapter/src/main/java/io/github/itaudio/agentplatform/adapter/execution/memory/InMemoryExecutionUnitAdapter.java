package io.github.itaudio.agentplatform.adapter.execution.memory;

import io.github.itaudio.agentplatform.adapter.execution.AbstractExecutionUnit;
import io.github.itaudio.agentplatform.spec.PortImplementationIds;
import io.github.itaudio.agentplatform.spi.execution.ExecutionUnitPort;
import io.github.itaudio.agentplatform.spi.execution.store.ExecutionStore;

/**
 * 内存态执行单元 —— 无数据库部署与测试使用。
 *
 * <p><b>它是降级实现</b>：数据不跨进程存活，{@link #degraded()} 如实返回 {@code true}。
 * 降级必须显式可见：静默降级比直接失败更危险。
 *
 * <p>编排逻辑全部继承自 {@link AbstractExecutionUnit}，
 * 本类只声明存储与降级事实 —— 与数据库实现的差异仅此而已。
 */
public final class InMemoryExecutionUnitAdapter extends AbstractExecutionUnit {

    /** 实现标识。 */
    public static final String IMPLEMENTATION_ID = PortImplementationIds.EXECUTION_UNIT_IN_MEMORY;

    /** 端口标识。 */
    public static final String PORT_ID = ExecutionUnitPort.PORT_ID;

    /**
     * 构造执行单元。
     *
     * @param store 存储实现
     */
    public InMemoryExecutionUnitAdapter(ExecutionStore store) {
        super(store);
    }

    @Override
    public boolean degraded() {
        // 内存态：进程退出即丢数据，必须如实声明。
        return true;
    }
}
