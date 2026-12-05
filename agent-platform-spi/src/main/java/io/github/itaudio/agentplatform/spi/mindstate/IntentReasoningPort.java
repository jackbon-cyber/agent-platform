package io.github.itaudio.agentplatform.spi.mindstate;

import io.github.itaudio.agentplatform.spi.port.CapabilityAware;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * 意图推理端口 —— 检索<b>之前</b>那个「此刻该想起什么」的独立环节。
 *
 * <p><b>为什么它必须独立成端口，而不是检索的一个可选参数</b>：
 * 「先想」是<b>承重结构</b>，不是提示词技巧，也不是检索后的排序规则。
 * 一旦它被做成检索端口的一个参数或一个策略实现，
 * 它就会退化成「检索前调一下提示词」——
 * 那恰恰是它必须避免的失败形态。
 * 独立成端口，它才有<b>明确的输入与输出契约</b>，
 * 也才能被单独测试、单独降级、单独替换。
 *
 * <p><b>为什么可访问状态与当前时刻是入参</b>：
 * <ul>
 *   <li>{@code accessibleStates} 是<b>入参</b>而非实现自己去读存储 ——
 *       「只用当前作用域下的状态」这条纪律因此落在<b>调用方</b>的组装上，
 *       而调用方拿到的正是已经过作用域过滤的结果。
 *       若实现自己去读存储，它就得自己解析作用域，
 *       而那一刻的当前作用域未必是这次推理该用的作用域。</li>
 *   <li>{@code now} 是<b>入参</b>而非实现内部取当前时间 ——
 *       「不使用未来信息」这条纪律因此<b>可测</b>：
 *       测试可以给一个固定的过去时刻，断言晚于它的状态不被用作依据。</li>
 * </ul>
 *
 * <p><b>为什么返回 {@link Optional} 而不是直接返回意图</b>：
 * 「没有意图」与「意图没有依据」是<b>两件事</b>，不能混成同一个形态。
 * 冷启动（用户还没有任何心智状态）是一个真实场景，
 * 那时<b>没有任何可引用的状态标识</b>，
 * 而「无依据的意图」在契约层<b>不可表示</b>（见 {@link ReasonedIntent}）。
 * 于是「此刻没有意图」的唯一正确表示就是<b>缺席</b> ——
 * {@link Optional#empty()} 表达「没有意图」，
 * 而不是「一条没有依据的意图」。
 * 这个区分是下游「不静默回退」得以成立的前提：
 * 拿到空可选的调用方知道要走原话路径并<b>记录回退事实</b>，
 * 而拿到一条意图的调用方知道它<b>有依据可查</b>。
 *
 * <p><b>为什么降级不是失败</b>：
 * spec 明令「依赖不可用时 SHALL 使用降级实现而非直接失败」，
 * 且降级实现 SHALL 产出<b>结构完整、依据简化</b>的意图 ——
 * 依据简化指的是「只引用它实际用到的那几条最近状态」，
 * 而<b>不是</b>「没有依据」：
 * 空意图会让整条记忆链路在模型抖动时静默失效，那比效果打折严重得多。
 * 降级事实由 {@link ReasonedIntent#degraded()} 承载，随意图一路传到下游，
 * 因此降级是<b>被记录的</b>而不是静默的。
 *
 * <p><b>能力必须如实声明</b>：装配期据此判定所选实现是否满足智能体定义的要求
 * （是否产出结构化意图、是否支持依据标注、推理开销等级）。
 * 能力维度键名见本接口上的常量
 * （{@link #PRODUCES_STRUCTURED_INTENT}、{@link #SUPPORTS_BASIS_ANNOTATION}、
 * {@link #REASONING_COST_LEVEL}、{@link #DEGRADED}）。
 *
 * <p><b>零技术栈</b>：本接口只用 JDK 类型与平台自身的端口能力类型。
 */
public interface IntentReasoningPort extends CapabilityAware {

    /** 端口标识。 */
    String PORT_ID = "memory.intent";

    /**
     * 能力维度键名 —— 声明本实现是否产出结构化意图。
     *
     * <p>取值约定为字符串 {@code "true"} / {@code "false"}。
     * 只产出散文的实现必须如实声明 {@code "false"} ——
     * 谎称支持会让装配期放行一个无法喂给检索通道的实现，
     * 而症状要等到检索时才暴露成「关键词永远是空的」。
     */
    String PRODUCES_STRUCTURED_INTENT = "producesStructuredIntent";

    /**
     * 能力维度键名 —— 声明本实现是否支持依据标注。
     *
     * <p>取值约定为字符串 {@code "true"} / {@code "false"}。
     * 不支持依据标注的实现必须如实声明 {@code "false"} ——
     * 谎称支持会让调用方以为每条意图都能回查依据，
     * 而实际上「可检查」这条要求已经落空了。
     */
    String SUPPORTS_BASIS_ANNOTATION = "supportsBasisAnnotation";

    /**
     * 能力维度键名 —— 声明本实现的推理开销等级。
     *
     * <p>取值为档位字符串（如 {@code "light"}、{@code "heavy"}）；
     * 未声明即「没说」，不等于「开销低」。
     */
    String REASONING_COST_LEVEL = "reasoningCostLevel";

    /**
     * 能力维度键名 —— 声明本实现是否为降级实现。
     *
     * <p><b>为什么指向平台级常量而不是自己定义一个字面量</b>：
     * 降级快照与降级指标都是<b>跨端口</b>的 ——
     * 各端口自带一份字面量，键名迟早漂移，
     * 于是「这个实现是不是降级的」没有统一判据，
     * 装配期与运行期各认一套，降级事实就在快照里被漏记。
     */
    String DEGRADED = PortCapability.DEGRADED;

    /**
     * 依据当前上下文、角色设定与可访问的心智状态，推理出这一刻的意图。
     *
     * <p><b>实现 SHALL 先做时间截断</b>：发生时间晚于 {@code now} 的状态
     * 不得被用作依据 —— 意图推理不得使用未来信息。
     * 截断之后若已无任何可引用的状态，
     * 实现 SHALL 返回 {@link Optional#empty()}，
     * 而<b>不是</b>产出一条无依据的意图（无依据的意图在契约层不可表示）。
     *
     * <p><b>空可选表达「没有意图」，不表达「意图没有依据」</b>：
     * 调用方拿到空可选时，知道此刻没有可依据的状态，
     * 应当走「不静默回退」的路径并<b>记录回退事实</b>；
     * 拿到意图时，知道它<b>有依据可查</b>。
     *
     * @param currentContext   当前对话上下文；不可为 {@code null}
     * @param persona          角色设定；可为 {@code null}（表示无角色设定）
     * @param accessibleStates 当前作用域下可访问的心智状态；不可为 {@code null}
     * @param now              当前时刻，用于时间截断；不可为 {@code null}
     * @return 推理出的意图；此刻没有可依据的状态时返回空
     * @throws IllegalArgumentException 参数非法时抛出
     */
    Optional<ReasonedIntent> reason(
            String currentContext,
            String persona,
            List<MindStateRecord> accessibleStates,
            Instant now);

    /**
     * 返回本实现声明的能力维度。
     *
     * <p><b>必须如实声明</b>：
     * 降级实现必须声明 {@link PortCapability#DEGRADED} 为 {@code "true"}，
     * 且<b>不得</b>声明 {@link PortCapability#VECTOR_DIMENSION}。
     *
     * @return 能力维度；不可为 {@code null}
     */
    @Override
    PortCapability capability();
}
