package io.github.itaudio.agentplatform.adapter.orchestration.skill;

import io.github.itaudio.agentplatform.adapter.contract.ContractVerificationRegistry;
import io.github.itaudio.agentplatform.adapter.contract.SkillExecutionContract;
import io.github.itaudio.agentplatform.adapter.orchestration.skill.FallbackSkillExecutionAdapter;
import io.github.itaudio.agentplatform.adapter.orchestration.skill.InMemorySkillExecutionAdapter;
import io.github.itaudio.agentplatform.spi.orchestration.SkillExecutionPort;
import io.github.itaudio.agentplatform.spi.skill.SkillDescriptor;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * 技能执行端口的契约测试运行器 —— 把<b>全部</b>实现喂进同一组契约断言。
 *
 * <p><b>这就是 spec「同一端口的多个实现通过同一组契约测试」的落点</b>：
 * 新增一个实现只需在本类的 {@link #implementations()} 里加一条，
 * 它就自动受 {@link SkillExecutionContract} 的全部断言约束。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SkillExecutionContractTest {

    /**
     * 契约测试跑完后登记本端口已验证的实现。
     *
     * <p><b>为什么要登记</b>：门禁按「已验证实现清单」核对本次装配选中的实现。
     * 不登记的实现会被门禁拒绝进入装配 —— 这正是「新增实现却忘了加进契约测试」
     * 应当被拦住的情形。
     */
    @org.junit.jupiter.api.AfterAll
    void registerVerifiedImplementations() {
        for (String implementationId : List.of(
                InMemorySkillExecutionAdapter.IMPLEMENTATION_ID,
                FallbackSkillExecutionAdapter.IMPLEMENTATION_ID)) {
            ContractVerificationRegistry.markVerified("orchestration.skill", implementationId);
        }
    }

    /**
     * 全部技能执行实现 —— 新增实现只需在这里加一条。
     *
     * @return 实现清单
     */
    Stream<Arguments> implementations() {
        return Stream.of(
                Arguments.of(
                        "InMemorySkillExecutionAdapter（生产实现）",
                        (Supplier<SkillExecutionPort>)
                                SkillExecutionContractTest::productionExecutor),
                Arguments.of(
                        "FallbackSkillExecutionAdapter（降级实现）",
                        (Supplier<SkillExecutionPort>) FallbackSkillExecutionAdapter::new));
    }

    /**
     * 产出一条带技能目录的生产实现。
     *
     * @return 生产实现
     */
    private static SkillExecutionPort productionExecutor() {
        Map<String, SkillDescriptor> catalog = Map.of(
                SkillExecutionContract.SKILL_ID,
                SkillExecutionContract.skillDescriptor(SkillExecutionContract.SKILL_ID));
        Map<String, List<String>> requiredArguments = Map.of(
                SkillExecutionContract.SKILL_ID,
                List.of(SkillExecutionContract.REQUIRED_ARGUMENT));
        return new InMemorySkillExecutionAdapter(catalog, requiredArguments);
    }

    @ParameterizedTest(name = "技能执行契约 · {0}")
    @MethodSource("implementations")
    @DisplayName("契约 全部技能执行实现通过同一组契约断言")
    void everyImplementationPassesTheSameContract(
            String implementationName, Supplier<SkillExecutionPort> executorFactory) {
        SkillExecutionContract.verify(executorFactory);
    }

    @Test
    @DisplayName("契约 实现清单中必须同时存在降级实现与非降级实现")
    void implementationListCoversBothDegradedAndProduction() {
        List<SkillExecutionContract.Implementation> implementations = List.of(
                new SkillExecutionContract.Implementation(
                        "InMemorySkillExecutionAdapter（生产实现）",
                        SkillExecutionContractTest::productionExecutor),
                new SkillExecutionContract.Implementation(
                        "FallbackSkillExecutionAdapter（降级实现）",
                        FallbackSkillExecutionAdapter::new));

        SkillExecutionContract.implementationsMustIncludeBothDegradedAndProduction(implementations);
    }
}
