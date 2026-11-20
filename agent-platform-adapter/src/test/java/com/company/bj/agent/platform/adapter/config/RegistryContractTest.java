package com.company.bj.agent.platform.adapter.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.company.bj.agent.platform.adapter.config.local.LocalRegistryAdapter;
import com.company.bj.agent.platform.adapter.contract.RegistryContract;
import com.company.bj.agent.platform.spi.config.AiRegistryPort;
import java.util.List;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * 注册中心端口的契约测试运行器 —— 把<b>全部</b>实现喂进同一组契约断言。
 *
 * <p><b>这就是 spec「同一端口的多个实现通过同一组契约测试」的落点</b>：
 * 新增一个实现只需在本类的 {@link #implementations()} 里加一条 ——
 * 它就自动受 {@link RegistryContract} 的全部断言约束。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RegistryContractTest {

    @ParameterizedTest(name = "注册中心契约 · {0}")
    @MethodSource("implementations")
    @DisplayName("契约 全部注册中心实现通过同一组契约断言")
    void everyImplementationPassesTheSameContract(
            String implementationName, Supplier<AiRegistryPort> registryFactory) {
        RegistryContract.verify(registryFactory);
    }

    @Test
    @DisplayName("契约 实现清单中同时存在降级实现与非降级实现")
    void implementationListContainsBothDegradedAndProductionImplementations() {
        RegistryContract.implementationsMustIncludeBothDegradedAndProduction(
                implementationEntries());
    }

    /**
     * 全部注册中心实现 —— 新增实现只需在这里加一条。
     *
     * @return 实现清单
     */
    Stream<Arguments> implementations() {
        return implementationEntries().stream()
                .map(entry -> Arguments.of(entry.name(), entry.registryFactory()));
    }

    /**
     * 全部注册中心实现条目 —— 参数化运行与清单级断言共用的<b>单一来源</b>。
     *
     * @return 实现条目清单
     */
    private List<RegistryContract.Implementation> implementationEntries() {
        return List.of(
                new RegistryContract.Implementation(
                        "LocalRegistryAdapter（降级实现）",
                        (Supplier<AiRegistryPort>) LocalRegistryAdapter::new));
    }
}
