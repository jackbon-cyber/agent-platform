package io.github.itaudio.agentplatform.adapter.intent;

import io.github.itaudio.agentplatform.adapter.contract.ContractVerificationRegistry;
import io.github.itaudio.agentplatform.adapter.contract.IntentResolverContract;
import io.github.itaudio.agentplatform.adapter.intent.fallback.FallbackIntentResolver;
import io.github.itaudio.agentplatform.adapter.intent.rule.RuleTableIntentResolver;
import io.github.itaudio.agentplatform.spi.intent.IntentResolverPort;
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
 * 意图解析端口的契约测试运行器 —— 把<b>全部</b>实现喂进同一组契约断言。
 *
 * <p><b>这就是 spec「同一端口的多个实现通过同一组契约测试」的落点</b>：
 * 新增一个实现只需在本类的 {@link #implementations()} 里加一条，
 * 它就自动受 {@link IntentResolverContract} 的全部断言约束。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class IntentResolverContractTest {

    /**
     * 契约测试跑完后登记本端口已验证的实现。
     */
    @org.junit.jupiter.api.AfterAll
    void registerVerifiedImplementations() {
        ContractVerificationRegistry.markVerified(
                "intent.resolver", RuleTableIntentResolver.IMPLEMENTATION_ID);
        ContractVerificationRegistry.markVerified(
                "intent.resolver", FallbackIntentResolver.IMPLEMENTATION_ID);
    }

    /** 契约测试使用的规则条目。 */
    private static final List<IntentResolverPort.Constants.Rule> RULES = List.of(
            new IntentResolverPort.Constants.Rule(
                    "sales.query",
                    List.of("查询{period}的销售额"),
                    List.of("period")),
            new IntentResolverPort.Constants.Rule(
                    "greeting",
                    List.of("你好", "hello"),
                    List.of()));

    /**
     * 全部意图解析实现 —— 新增实现只需在这里加一条。
     *
     * @return 实现清单
     */
    Stream<Arguments> implementations() {
        return Stream.of(
                Arguments.of(
                        "RuleTableIntentResolver（生产实现）",
                        (Supplier<IntentResolverPort>)
                                IntentResolverContractTest::productionResolver),
                Arguments.of(
                        "FallbackIntentResolver（降级实现）",
                        (Supplier<IntentResolverPort>) FallbackIntentResolver::new));
    }

    /**
     * 产出一条带规则表的生产实现。
     *
     * <p><b>为什么这里不预先调用 {@code loadRules()}</b>：
     * 契约套件里有一条断言专门验证「规则表未加载时解析必须被拒绝」——
     * 若工厂预先加载，那条断言就永远无法成立。
     * 工厂只负责「产出一个干净实例」，加载与否由断言自己决定。
     *
     * @return 生产实现
     */
    private static IntentResolverPort productionResolver() {
        return new RuleTableIntentResolver(RULES);
    }

    @ParameterizedTest(name = "意图解析契约 · {0}")
    @MethodSource("implementations")
    @DisplayName("契约 全部意图解析实现通过同一组契约断言")
    void everyImplementationPassesTheSameContract(
            String implementationName, Supplier<IntentResolverPort> resolverFactory) {
        IntentResolverContract.verify(resolverFactory);
    }

    @Test
    @DisplayName("契约 实现清单中必须同时存在降级实现与非降级实现")
    void implementationListCoversBothDegradedAndProduction() {
        List<IntentResolverContract.Implementation> implementations = List.of(
                new IntentResolverContract.Implementation(
                        "RuleTableIntentResolver（生产实现）",
                        IntentResolverContractTest::productionResolver),
                new IntentResolverContract.Implementation(
                        "FallbackIntentResolver（降级实现）",
                        FallbackIntentResolver::new));

        IntentResolverContract.implementationsMustIncludeBothDegradedAndProduction(implementations);
    }
}
