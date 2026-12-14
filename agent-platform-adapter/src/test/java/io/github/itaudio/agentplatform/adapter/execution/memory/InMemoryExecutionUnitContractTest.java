package io.github.itaudio.agentplatform.adapter.execution.memory;

import io.github.itaudio.agentplatform.adapter.contract.ContractVerificationRegistry;
import io.github.itaudio.agentplatform.adapter.contract.ExecutionUnitContract;
import io.github.itaudio.agentplatform.spi.execution.ExecutionUnitPort;
import org.junit.jupiter.api.AfterAll;

/**
 * 内存态执行单元对共享契约的验证。
 *
 * <p>与真实 PostgreSQL 实现跑的是同一组断言（{@link ExecutionUnitContract}）：
 * 契约是唯一的行为真相来源，两种实现的结论必须一致。
 *
 * <p><b>为什么可以在 {@code @AfterAll} 里登记</b>：
 * 内存实现不依赖任何外部环境，不可能被跳过 ——
 * 走到这里就意味着断言真的跑过。
 * 需要环境的生产实现<b>不</b>能这样登记（环境不可用时登记就是撒谎）。
 */
class InMemoryExecutionUnitContractTest extends ExecutionUnitContract {

    @Override
    protected ExecutionUnitPort newPort() {
        return new InMemoryExecutionUnitAdapter(new InMemoryExecutionStore("tenant-1"));
    }

    /**
     * 契约断言跑完后登记「该实现已验证」。
     */
    @AfterAll
    static void registerVerifiedImplementation() {
        ContractVerificationRegistry.markVerified(
                ExecutionUnitPort.PORT_ID, InMemoryExecutionUnitAdapter.IMPLEMENTATION_ID);
    }
}
