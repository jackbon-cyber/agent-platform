package io.github.itaudio.agentplatform.adapter.orchestration.skill;

import io.github.itaudio.agentplatform.spec.PortImplementationIds;
import io.github.itaudio.agentplatform.spi.orchestration.SkillArgumentBinding;

import io.github.itaudio.agentplatform.spi.orchestration.SkillExecutionPort;
import io.github.itaudio.agentplatform.spi.orchestration.SkillExecutionRequest;
import io.github.itaudio.agentplatform.spi.orchestration.SkillExecutionResult;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import io.github.itaudio.agentplatform.spi.skill.SkillDescriptor;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 兜底技能执行器 —— 第 6 层的<b>降级实现</b>。
 *
 * <p><b>它是降级实现，不是「测试替身」</b>：
 * spec 要求「每个端口 SHALL 至少提供一个降级实现」，
 * 依赖不可用时平台 SHALL 使用降级实现而非直接失败。
 * 本类承担的正是这一角色 ——
 * 真实技能执行环境不可用时（离线演示、技能来源故障），
 * 编排链路仍然跑得通，返回一个<b>确定的</b>结果而不是把异常抛给业务方。
 *
 * <p><b>为什么参数绑定在降级实现里也不报错</b>：
 * 降级的意义是「让链路继续跑」——
 * 若降级实现因为缺参数而失败，
 * 那它比生产实现还严格，降级反而成了新的故障点。
 * 它<b>如实报告</b>哪些参数没绑上，但不因此拒绝执行。
 *
 * <p><b>零第三方依赖</b>：只用 JDK 类型与 spi 契约。
 */
public final class FallbackSkillExecutionAdapter implements SkillExecutionPort {

    /** 实现标识。 */
    public static final String IMPLEMENTATION_ID = PortImplementationIds.ORCHESTRATION_SKILL_FALLBACK;

    /** 端口标识。 */
    public static final String PORT_ID = SkillExecutionPort.PORT_ID;

    /** 默认输出文本 —— 降级执行的确定性结果。 */
    public static final String DEFAULT_OUTPUT = "技能执行环境不可用，已返回降级结果";

    /** 降级技能描述的统一来源标识。 */
    public static final String DEGRADED_SOURCE = "degraded";

    /** 降级技能描述的统一技能标识。 */
    public static final String DEGRADED_SKILL_ID = "fallback";

    /** 执行序号 —— 保证结果可区分。 */
    private final AtomicLong executionSequence = new AtomicLong();

    /** 输出文本。 */
    private final String output;

    /**
     * 以默认输出文本创建。
     */
    public FallbackSkillExecutionAdapter() {
        this(DEFAULT_OUTPUT);
    }

    /**
     * 以指定输出文本创建。
     *
     * @param output 输出文本；不可为空白
     * @throws IllegalArgumentException 输出文本为空白时抛出
     */
    public FallbackSkillExecutionAdapter(String output) {
        if (output == null || output.isBlank()) {
            throw new IllegalArgumentException("降级执行输出文本不能为空");
        }
        this.output = output;
    }

    @Override
    public String id() {
        return IMPLEMENTATION_ID;
    }

    @Override
    public SkillDescriptor resolve(String skillCompositeId) {
        if (skillCompositeId == null || skillCompositeId.isBlank()) {
            throw new IllegalArgumentException("技能复合标识不能为空");
        }
        // 降级实现不认识具体技能 ——
        // 它对任何技能标识都给出一个「占位技能描述」，
        // 让调用方的链路能继续走下去。
        return new SkillDescriptor(
                DEGRADED_SKILL_ID,
                DEGRADED_SKILL_ID,
                "降级技能占位描述",
                output,
                DEGRADED_SOURCE);
    }

    @Override
    public SkillArgumentBinding bindArguments(
            String skillCompositeId, Map<String, Object> arguments) {
        if (skillCompositeId == null || skillCompositeId.isBlank()) {
            throw new IllegalArgumentException("技能复合标识不能为空");
        }
        String normalizedId = skillCompositeId.trim();
        List<String> bound = arguments == null || arguments.isEmpty()
                ? List.of()
                : arguments.keySet().stream().map(String::trim).toList();
        // 降级实现不报错缺失参数 ——
        // 它如实报告绑上了哪些，但不因缺失而拒绝执行。
        return new SkillArgumentBinding(normalizedId, bound, List.of());
    }

    @Override
    public SkillExecutionResult execute(SkillExecutionRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("技能执行请求不能为空");
        }
        long sequence = executionSequence.incrementAndGet();
        return SkillExecutionResult.completed(
                request.skillCompositeId(),
                output + "（执行序号 " + sequence + "）");
    }

    @Override
    public PortCapability capability() {
        return new PortCapability(Map.of(
                DEGRADED, "true",
                SUPPORTS_SANDBOX, "false"));
    }
}
