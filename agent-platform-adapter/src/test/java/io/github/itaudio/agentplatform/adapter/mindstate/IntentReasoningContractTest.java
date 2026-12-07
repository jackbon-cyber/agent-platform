package io.github.itaudio.agentplatform.adapter.mindstate;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.adapter.contract.ContractVerificationRegistry;
import io.github.itaudio.agentplatform.adapter.contract.IntentReasoningContract;
import io.github.itaudio.agentplatform.adapter.mindstate.intent.FallbackIntentReasoningAdapter;
import io.github.itaudio.agentplatform.adapter.mindstate.intent.LlmIntentReasoningAdapter;
import io.github.itaudio.agentplatform.spi.mindstate.IntentReasoningPort;
import io.github.itaudio.agentplatform.spi.mindstate.MindStateRecord;
import io.github.itaudio.agentplatform.spi.model.ModelProviderPort;
import io.github.itaudio.agentplatform.spi.model.ModelRequest;
import io.github.itaudio.agentplatform.spi.model.ModelResponse;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * 意图推理端口的契约测试运行器 —— 把<b>全部</b>实现喂进同一组契约断言。
 *
 * <p><b>新增一个实现只需在本类的 {@link #implementations()} 里加一条</b>，
 * 它就自动受 {@link IntentReasoningContract} 的全部断言约束。
 *
 * <p><b>为什么生产实现用假模型提供方而不是真实模型</b>：
 * 契约断言要回答的是「实现的<b>行为</b>对不对」，
 * 而模型质量不是契约的一部分 ——
 * 真实模型会让测试变成「模型今天心情好不好」的度量。
 * 假提供方返回<b>固定的合规输出</b>，
 * 于是「模型给出了合规 JSON 时实现是否正确处理它」这件事被确定性地验证。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class IntentReasoningContractTest {

    /**
     * 契约测试跑完后登记本端口已验证的实现。
     *
     * @param registry 登记入口
     */
    @AfterAll
    void registerVerifiedImplementations() {
        for (String implementationId : List.of(
                LlmIntentReasoningAdapter.IMPLEMENTATION_ID,
                FallbackIntentReasoningAdapter.IMPLEMENTATION_ID)) {
            ContractVerificationRegistry.markVerified("memory.intent", implementationId);
        }
    }

    @ParameterizedTest(name = "意图推理契约 · {0}")
    @MethodSource("implementations")
    @DisplayName("契约 全部意图推理实现通过同一组契约断言")
    void everyImplementationPassesTheSameContract(
            String implementationName, IntentReasoningContract.Fixture fixture) {
        IntentReasoningContract.verify(fixture);
    }

    /**
     * 全部意图推理实现 —— 新增实现只需在这里加一条。
     *
     * @return 实现清单
     */
    Stream<Arguments> implementations() {
        return Stream.of(
                Arguments.of(
                        "LlmIntentReasoningAdapter（模型推理）",
                        llmFixture()),
                Arguments.of(
                        "FallbackIntentReasoningAdapter（降级实现）",
                        fallbackFixture()));
    }

    /**
     * 构造模型推理实现的数据夹具 —— 配一个返回固定合规 JSON 的假提供方。
     *
     * @return 数据夹具
     */
    private static IntentReasoningContract.Fixture llmFixture() {
        return new IntentReasoningContract.Fixture(
                new LlmIntentReasoningAdapter(new FixedJsonModelProvider(), "test-model"),
                states());
    }

    /**
     * 构造降级实现的数据夹具。
     *
     * @return 数据夹具
     */
    private static IntentReasoningContract.Fixture fallbackFixture() {
        return new IntentReasoningContract.Fixture(
                new FallbackIntentReasoningAdapter(),
                states());
    }

    /**
     * 构造契约使用的可访问状态。
     *
     * <p><b>为什么发生时间早于 {@code NOW}</b>：
     * 时间截断是契约的一部分 ——
     * 若夹具里的状态都在「未来」，截断后就没有依据了。
     *
     * @return 状态清单
     */
    private static List<MindStateRecord> states() {
        return List.of(new MindStateRecord(
                IntentReasoningContract.STATE_ID,
                "tenant-1",
                "alice",
                IntentReasoningContract.DIMENSION,
                IntentReasoningContract.VALUE,
                0.9,
                IntentReasoningContract.NOW.minusSeconds(3600),
                false));
    }

    @Test
    @DisplayName("意图推理 端口标识与实现标识必须逐字一致")
    void intentPortIdentifiersMustMatchTheContract() {
        assertThat(IntentReasoningPort.PORT_ID)
                .as("意图推理端口标识必须是 memory.intent —— 配置与实现的标识必须逐字一致")
                .isEqualTo("memory.intent");
        assertThat(LlmIntentReasoningAdapter.PORT_ID)
                .as("实现的端口标识必须与契约常量逐字一致")
                .isEqualTo(IntentReasoningPort.PORT_ID);
        assertThat(FallbackIntentReasoningAdapter.PORT_ID)
                .as("实现的端口标识必须与契约常量逐字一致")
                .isEqualTo(IntentReasoningPort.PORT_ID);
    }

    @Test
    @DisplayName("意图推理 模型输出无法解析时必须降级而不是抛出")
    void unparsableModelOutputMustFallBackInsteadOfThrowing() {
        LlmIntentReasoningAdapter adapter = new LlmIntentReasoningAdapter(
                new FixedJsonModelProvider("这不是 JSON"), "test-model");

        var intent = adapter.reason(
                IntentReasoningContract.CONTEXT,
                IntentReasoningContract.PERSONA,
                states(),
                IntentReasoningContract.NOW);

        assertThat(intent)
                .as("模型输出不合规时必须降级产出意图 —— 直接抛出会让整轮对话中断")
                .isPresent();
        assertThat(intent.orElseThrow().degraded())
                .as("降级事实必须标记在意图上 —— 否则下游看到的就是一条「正常」的意图")
                .isTrue();
        assertThat(intent.orElseThrow().basisStateIds())
                .as("降级意图仍必须有依据 —— 无依据的意图在契约层不可表示")
                .isNotEmpty();
    }

    @Test
    @DisplayName("意图推理 模型不可用时必须降级而不是抛出")
    void unavailableModelMustFallBackInsteadOfThrowing() {
        LlmIntentReasoningAdapter adapter = new LlmIntentReasoningAdapter(
                new FailingModelProvider(), "test-model");

        var intent = adapter.reason(
                IntentReasoningContract.CONTEXT,
                IntentReasoningContract.PERSONA,
                states(),
                IntentReasoningContract.NOW);

        assertThat(intent)
                .as("模型不可用时必须降级 —— 模型抖动不该让整条记忆链路失效")
                .isPresent();
        assertThat(intent.orElseThrow().degraded())
                .as("降级事实必须被标记")
                .isTrue();
    }

    @Test
    @DisplayName("意图推理 只有未来状态时必须返回空意图而不是调用模型")
    void futureOnlyStatesMustYieldNoIntentWithoutCallingTheModel() {
        CountingModelProvider provider = new CountingModelProvider();
        LlmIntentReasoningAdapter adapter = new LlmIntentReasoningAdapter(provider, "test-model");

        var intent = adapter.reason(
                IntentReasoningContract.CONTEXT,
                IntentReasoningContract.PERSONA,
                List.of(new MindStateRecord(
                        "future-state",
                        "tenant-1",
                        "alice",
                        IntentReasoningContract.DIMENSION,
                        IntentReasoningContract.VALUE,
                        0.9,
                        IntentReasoningContract.NOW.plusSeconds(3600),
                        false)),
                IntentReasoningContract.NOW);

        assertThat(intent)
                .as("只有未来状态时必须返回空意图 —— 那条意图没有任何合法依据")
                .isEmpty();
        assertThat(provider.calls())
                .as("没有合法依据时不得调用模型 —— 白白花一次推理成本且可能引入未来信息")
                .isZero();
    }

    @Test
    @DisplayName("意图推理 模型不得收到发生时间在未来的状态")
    void modelMustNotReceiveFutureStates() {
        CapturingModelProvider provider = new CapturingModelProvider();
        LlmIntentReasoningAdapter adapter = new LlmIntentReasoningAdapter(provider, "test-model");

        adapter.reason(
                IntentReasoningContract.CONTEXT,
                IntentReasoningContract.PERSONA,
                List.of(
                        states().get(0),
                        new MindStateRecord(
                                "future-state",
                                "tenant-1",
                                "alice",
                                IntentReasoningContract.DIMENSION,
                                "未来的取值",
                                0.9,
                                IntentReasoningContract.NOW.plusSeconds(3600),
                                false)),
                IntentReasoningContract.NOW);

        assertThat(provider.lastPrompt())
                .as("未来状态不得进入提示词 —— 时间截断必须由代码保证而不是靠提示词")
                .doesNotContain("future-state");
        assertThat(provider.lastPrompt())
                .as("未来状态的取值不得进入提示词")
                .doesNotContain("未来的取值");
    }

    /**
     * 假模型提供方 —— 返回固定的合规 JSON 输出。
     */
    private static final class FixedJsonModelProvider implements ModelProviderPort {

        /** 固定输出文本。 */
        private final String output;

        /**
         * 构造假提供方。
         *
         * @param output 输出文本
         */
        private FixedJsonModelProvider(String output) {
            this.output = output;
        }

        /**
         * 构造返回合规 JSON 的假提供方。
         */
        private FixedJsonModelProvider() {
            this("{\"intentSummary\":\"需要想起用户此前的焦虑\","
                    + "\"retrievalKeywords\":[\"焦虑\",\"结束\"],"
                    + "\"basisStateIds\":[\"" + IntentReasoningContract.STATE_ID + "\"]}");
        }

        @Override
        public String id() {
            return "test-fixed-json";
        }

        @Override
        public boolean available() {
            return true;
        }

        @Override
        public ModelResponse complete(ModelRequest request) {
            return ModelResponse.of(output);
        }

        @Override
        public PortCapability capability() {
            return new PortCapability(Map.of(PROVIDER, id(), SUPPORTS_STREAMING, "false"));
        }
    }

    /**
     * 假模型提供方 —— 调用即失败，用于验证降级路径。
     */
    private static final class FailingModelProvider implements ModelProviderPort {

        @Override
        public String id() {
            return "test-failing";
        }

        @Override
        public boolean available() {
            return false;
        }

        @Override
        public ModelResponse complete(ModelRequest request) {
            throw new ModelProviderException("模型不可用");
        }

        @Override
        public PortCapability capability() {
            return new PortCapability(Map.of(PROVIDER, id(), SUPPORTS_STREAMING, "false"));
        }
    }

    /**
     * 假模型提供方 —— 记录调用次数，用于验证「没有合法依据时不调用模型」。
     */
    private static final class CountingModelProvider implements ModelProviderPort {

        /** 调用次数。 */
        private int calls;

        @Override
        public String id() {
            return "test-counting";
        }

        @Override
        public boolean available() {
            return true;
        }

        @Override
        public ModelResponse complete(ModelRequest request) {
            calls++;
            return ModelResponse.of("{\"intentSummary\":\"不该被调用\","
                    + "\"retrievalKeywords\":[\"x\"],"
                    + "\"basisStateIds\":[\"" + IntentReasoningContract.STATE_ID + "\"]}");
        }

        @Override
        public PortCapability capability() {
            return new PortCapability(Map.of(PROVIDER, id(), SUPPORTS_STREAMING, "false"));
        }

        /**
         * 返回调用次数。
         *
         * @return 调用次数
         */
        private int calls() {
            return calls;
        }
    }

    /**
     * 假模型提供方 —— 记录最后一次的提示词，用于验证时间截断。
     */
    private static final class CapturingModelProvider implements ModelProviderPort {

        /** 最后一次的用户提示词。 */
        private String lastPrompt = "";

        @Override
        public String id() {
            return "test-capturing";
        }

        @Override
        public boolean available() {
            return true;
        }

        @Override
        public ModelResponse complete(ModelRequest request) {
            lastPrompt = request.userPrompt();
            return ModelResponse.of("{\"intentSummary\":\"此刻要想起什么\","
                    + "\"retrievalKeywords\":[\"回忆\"],"
                    + "\"basisStateIds\":[\"" + IntentReasoningContract.STATE_ID + "\"]}");
        }

        @Override
        public PortCapability capability() {
            return new PortCapability(Map.of(PROVIDER, id(), SUPPORTS_STREAMING, "false"));
        }

        /**
         * 返回最后一次的用户提示词。
         *
         * @return 提示词文本
         */
        private String lastPrompt() {
            return lastPrompt;
        }
    }

    /**
     * 断言契约使用的时间点。
     *
     * <p><b>为什么单独断言</b>：
     * 契约里的 {@code NOW} 是「当前时刻」的定义来源 ——
     * 若它被改动，时间截断断言的语义就变了，
     * 而没有任何别的测试会发现。
     */
    @Test
    @DisplayName("意图推理 契约使用的当前时刻必须固定")
    void contractNowMustBeFixed() {
        assertThat(IntentReasoningContract.NOW)
                .as("契约的「当前时刻」必须固定 —— 否则时间截断断言失去确定性")
                .isEqualTo(Instant.parse("2026-12-05T10:00:00Z"));
    }
}
