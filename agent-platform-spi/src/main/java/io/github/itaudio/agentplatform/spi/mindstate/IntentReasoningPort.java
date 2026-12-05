package io.github.itaudio.agentplatform.spi.mindstate;

import io.github.itaudio.agentplatform.spi.port.CapabilityAware;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.time.Instant;
import java.util.List;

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
 * <p><b>为什么降级不是失败</b>：
 * spec 明令「依赖不可用时 SHALL 使用降级实现而非直接失败」，
 * 且降级实现 SHALL 产出<b>结构完整、依据可查</b>的意图 ——
 * 空意图会让整条记忆链路在模型抖动时静默失效，那比效果打折严重得多。
 * 降级事实由 {@link ReasonedIntent#degraded()} 承载，随意图一路传到下游，
 * 因此降级是<b>被记录的</b>而不是静默的。
 *
 * <p><b>能力必须如实声明</b>：装配期据此判定所选实现是否满足智能体定义的要求
 * （是否产出结构化意图、是否支持依据标注、推理开销等级）。
 * 探测项见 {@link MindStateCapabilityDescriptor}。
 *
 * <p><b>零技术栈</b>：本接口只用 JDK 类型与平台自身的端口能力类型。
 */
public interface IntentReasoningPort extends CapabilityAware {

    /** 端口标识。 */
    String PORT_ID = "memory.intent";

    /**
     * 依据当前上下文、角色设定与可访问的心智状态，推理出这一刻的意图。
     *
     * @param currentContext   当前对话上下文；不可为 {@code null}
     * @param persona          角色设定；可为 {@code null}（表示无角色设定）
     * @param accessibleStates 当前作用域下可访问的心智状态；不可为 {@code null}
     * @param now              当前时刻，用于时间截断；不可为 {@code null}
     * @return 推理出的意图；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     */
    ReasonedIntent reason(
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
