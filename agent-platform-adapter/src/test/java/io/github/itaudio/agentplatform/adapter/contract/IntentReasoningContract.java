package io.github.itaudio.agentplatform.adapter.contract;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.spi.mindstate.IntentReasoningPort;
import io.github.itaudio.agentplatform.spi.mindstate.MindStateRecord;
import io.github.itaudio.agentplatform.spi.mindstate.ReasonedIntent;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * 意图推理端口的契约断言套件 —— 全部实现共享同一组断言。
 *
 * <p><b>它守的是什么</b>：
 * 「先想再搜」这条架构的承重结构就是本端口。
 * 而它最容易悄悄失效的地方有三处：
 * <ul>
 *   <li><b>产出不是结构化的</b> —— 意图退化成一段散文，检索通道拿不到关键词；</li>
 *   <li><b>依据没标注</b> —— 意图驱动了检索，却无法回答「凭什么这样想」；</li>
 *   <li><b>用了未来信息</b> —— 拿还没发生的状态当依据，
 *       而那会让「此刻该怎么理解这个人」的答案掺进虚构内容。</li>
 * </ul>
 * 这三件事<b>都不会让任何别的测试失败</b> ——
 * 它们只能靠这道契约守护。
 *
 * <p><b>为什么降级实现也要产出意图</b>：
 * 降级不是「没有意图」，而是「意图结构完整但依据简化」。
 * 若降级返回空，模型抖动时整条记忆链路会<b>静默失效</b>，
 * 那比效果打折严重得多。
 * 但降级也<b>不得</b>产出空意图或无依据意图 ——
 * 「没有意图」与「意图没有依据」是两件事。
 */
public final class IntentReasoningContract {

    /** 当前上下文 —— 契约里用一句真实的用户话。 */
    public static final String CONTEXT = "用户说：哎，结束了。";

    /** 角色设定。 */
    public static final String PERSONA = "你是小暖，语气温柔";

    /** 固定的「当前时刻」—— 让时间截断可测。 */
    public static final Instant NOW = Instant.parse("2026-12-05T10:00:00Z");

    /** 契约使用的状态维度。 */
    public static final String DIMENSION = "emotion";

    /** 契约使用的状态取值。 */
    public static final String VALUE = "近期焦虑";

    /** 契约使用的状态标识。 */
    public static final String STATE_ID = "state-1";

    private IntentReasoningContract() {
    }

    /**
     * 核对一个实现是否满足意图推理契约。
     *
     * @param fixture 被测实现的数据夹具；不可为 {@code null}
     */
    public static void verify(Fixture fixture) {
        assertThat(fixture).as("数据夹具不能为空").isNotNull();
        intentIsStructured(fixture);
        intentCarriesBasisStateIds(fixture);
        futureStatesAreNotUsedAsBasis(fixture);
        degradationStateIsDeclared(fixture);
        degradedImplementationsMustNotDeclareVectorDimension(fixture);
        noStatesMeansNoIntent(fixture);
    }

    /**
     * 产出的意图必须是<b>结构化</b>的 —— 有概述、有检索关键词。
     *
     * <p><b>为什么这是契约的一部分</b>：
     * 意图的产出要<b>直接喂给检索</b> ——
     * 关键词进关键词通道，依据标识进可追溯通道。
     * 若产出是一段散文，下游就得再加一层解析，
     * 而错误恰恰发生在解析层。
     *
     * @param fixture 数据夹具
     */
    public static void intentIsStructured(Fixture fixture) {
        Optional<ReasonedIntent> intent = fixture.port().reason(
                CONTEXT, PERSONA, fixture.states(), NOW);

        assertThat(intent)
                .as("有可依据状态时必须产出意图 —— 空可选会让整条记忆链路静默失效")
                .isPresent();
        assertThat(intent.orElseThrow().intentSummary())
                .as("意图概述不得为空白 —— 空白概述对下游没有任何信息量")
                .isNotBlank();
        assertThat(intent.orElseThrow().retrievalKeywords())
                .as("检索关键词不得为空 —— 空关键词让关键词通道无事可做")
                .isNotEmpty();
    }

    /**
     * 意图必须标注它依据的状态标识。
     *
     * <p><b>为什么这是契约的一部分</b>：
     * spec 明令「意图推理 SHALL 标注其依据的状态标识」。
     * 无依据的意图在 {@link ReasonedIntent} 构造期即不可表示 ——
     * 但「标注了依据」与「标注的确实是这次用到的状态」是两件事，
     * 后者需要断言。
     *
     * @param fixture 数据夹具
     */
    public static void intentCarriesBasisStateIds(Fixture fixture) {
        Optional<ReasonedIntent> intent = fixture.port().reason(
                CONTEXT, PERSONA, fixture.states(), NOW);

        assertThat(intent.orElseThrow().basisStateIds())
                .as("意图必须标注依据的状态标识 —— 否则无法回答「凭什么这样想」")
                .contains(STATE_ID);
    }

    /**
     * 发生时间晚于「当前时刻」的状态<b>不得</b>被用作依据。
     *
     * <p><b>为什么这是契约的一部分</b>：
     * spec 明令「意图推理 SHALL NOT 使用当前时刻之后发生的状态」。
     * 而这条约束必须在<b>调用模型之前</b>生效 ——
     * 依赖模型自觉等于没有约束：
     * 模型完全可能把「未来状态」也写进依据里，
     * 而那时意图已经在驱动检索了。
     *
     * @param fixture 数据夹具
     */
    public static void futureStatesAreNotUsedAsBasis(Fixture fixture) {
        MindStateRecord futureState = new MindStateRecord(
                "future-state",
                "tenant-1",
                "alice",
                DIMENSION,
                VALUE,
                0.9,
                NOW.plusSeconds(3600),
                false);

        Optional<ReasonedIntent> intent = fixture.port().reason(
                CONTEXT, PERSONA, List.of(futureState), NOW);

        assertThat(intent)
                .as("只有未来状态可用时不得产出意图 —— 那条意图没有任何合法依据")
                .isEmpty();
    }

    /**
     * 降级事实必须被声明 —— 实现必须如实说明自己是不是降级的。
     *
     * @param fixture 数据夹具
     */
    public static void degradationStateIsDeclared(Fixture fixture) {
        String degraded = fixture.port().capability()
                .attribute(IntentReasoningPort.DEGRADED)
                .orElse(null);

        assertThat(degraded)
                .as("降级标记必须被声明 —— 否则降级事实无法与实现类名脱钩")
                .isNotNull();
        assertThat(degraded)
                .as("降级标记的取值必须是 true 或 false")
                .isIn("true", "false");
    }

    /**
     * 降级实现<b>不得</b>声明向量维度。
     *
     * <p><b>为什么这是契约的一部分</b>：
     * 谎报会让装配期维度校验通过，却与运行期行为相反 ——
     * 而这个端口根本不参与向量检索。
     *
     * @param fixture 数据夹具
     */
    public static void degradedImplementationsMustNotDeclareVectorDimension(Fixture fixture) {
        IntentReasoningPort port = fixture.port();
        boolean degraded = Boolean.parseBoolean(port.capability()
                .attribute(IntentReasoningPort.DEGRADED)
                .orElse("false"));
        boolean declaresDimension = port.capability()
                .declares(PortCapability.VECTOR_DIMENSION);

        assertThat(degraded && declaresDimension)
                .as("降级实现不得声明向量维度 —— 谎报会让装配期维度校验通过却与运行期行为相反")
                .isFalse();
    }

    /**
     * 没有可依据的状态时，必须返回<b>空可选</b>，而不是产出一条无依据的意图。
     *
     * <p><b>为什么这是契约的一部分</b>：
     * 「没有意图」与「意图没有依据」是<b>两件事</b>。
     * 冷启动（用户还没有任何心智状态）是真实场景，
     * 那时没有任何可引用的状态标识。
     * 产出一条空依据的意图会让下游<b>以为</b>有一条正常意图，
     * 于是走原话路径的事实<b>没有被记录</b> ——
     * 降级回退就变成了静默的。
     *
     * @param fixture 数据夹具
     */
    public static void noStatesMeansNoIntent(Fixture fixture) {
        Optional<ReasonedIntent> intent = fixture.port().reason(
                CONTEXT, PERSONA, List.of(), NOW);

        assertThat(intent)
                .as("没有可依据的状态时必须返回空可选 —— "
                        + "「没有意图」与「意图没有依据」是两件事，混同会让回退静默")
                .isEmpty();
    }

    /**
     * 数据夹具 —— 为某个实现提供「可访问状态」与被测端口。
     *
     * @param port   被测的意图推理端口
     * @param states 该实现可见的心智状态
     */
    public record Fixture(IntentReasoningPort port, List<MindStateRecord> states) {
    }
}
