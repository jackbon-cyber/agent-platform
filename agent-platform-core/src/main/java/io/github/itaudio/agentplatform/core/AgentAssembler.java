package io.github.itaudio.agentplatform.core;

import io.github.itaudio.agentplatform.adapter.HarnessAgentFacade;
import io.github.itaudio.agentplatform.core.assembly.CodeSpecSupplement;
import io.github.itaudio.agentplatform.core.assembly.SpecMerger;
import io.github.itaudio.agentplatform.core.prompt.PromptComposer;
import io.github.itaudio.agentplatform.spi.audit.AssemblyFailure;
import io.github.itaudio.agentplatform.spi.audit.AssemblySnapshot;
import io.github.itaudio.agentplatform.spi.audit.AssemblySnapshotStore;
import io.github.itaudio.agentplatform.spi.capability.AgentBuilder;
import io.github.itaudio.agentplatform.spi.capability.AgentHandle;
import io.github.itaudio.agentplatform.spi.capability.CapabilityAssembly;
import io.github.itaudio.agentplatform.spi.capability.CapabilityContext;
import io.github.itaudio.agentplatform.spi.capability.CapabilityRegistry;
import io.github.itaudio.agentplatform.spec.AgentSpec;
import io.github.itaudio.agentplatform.spec.Metadata;
import io.github.itaudio.agentplatform.spec.ModelSpec;
import io.github.itaudio.agentplatform.spec.SessionPolicy;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 装配门面 —— 业务侧"按定义装配出可运行智能体"的<b>单一入口</b>。
 *
 * <p>装配流程：
 * <ol>
 *   <li>交由注册表完成能力校验、排序与装配 —— 注册表独占装配域，
 *       并自行把定义的基础系统提示词贡献为 {@code BASE} 片段；</li>
 *   <li>从装配结果取回本次装配收集到的提示词片段；</li>
 *   <li>用 {@link PromptComposer} 按固定优先级合成系统提示词，写入构建器；</li>
 *   <li>经 {@link HarnessAgentFacade} 产出智能体句柄（平台类型）；</li>
 *   <li>产出审计快照，或在失败时留下失败记录。</li>
 * </ol>
 *
 * <p><b>本类不创建装配域，也不注入 BASE 片段</b> ——
 * 那两件事都由注册表负责。少一层就少一条路径：
 * 直接调用 {@code registry.assemble(spec, context)} 与经由本类装配，
 * 得到完全相同的片段集合与合成结果。
 *
 * <p><b>幂等性</b>：每次调用都由注册表使用全新的构建器与全新的片段收集域 ——
 * 同一份定义连续装配两次，工具集合与提示词片段完全相同，不累积、不重复。
 *
 * <p>框架类型不出现在本类的任何公开签名上：智能体句柄以平台类型
 * {@link io.github.itaudio.agentplatform.spi.capability.AgentHandle} 返回；
 * 框架智能体完全藏在 adapter 的实现类内部。
 */
public final class AgentAssembler {

    /** 能力注册表。 */
    private final CapabilityRegistry registry;

    /** 时钟；用于装配时间戳，使快照时间可测。 */
    private final Clock clock;

    /**
     * 构造装配门面。
     *
     * @param registry 能力注册表
     * @param clock 时钟
     */
    private AgentAssembler(CapabilityRegistry registry, Clock clock) {
        this.registry = registry;
        this.clock = clock;
    }

    /**
     * 创建装配门面。
     *
     * @param registry 能力注册表
     * @return 装配门面
     */
    public static AgentAssembler create(CapabilityRegistry registry) {
        return create(registry, Clock.systemUTC());
    }

    /**
     * 创建装配门面（可指定时钟，供测试断言装配时间戳）。
     *
     * @param registry 能力注册表
     * @param clock 时钟
     * @return 装配门面
     */
    public static AgentAssembler create(CapabilityRegistry registry, Clock clock) {
        if (registry == null) {
            throw new IllegalArgumentException("能力注册表不能为空");
        }
        return new AgentAssembler(registry, clock == null ? Clock.systemUTC() : clock);
    }

    /**
     * 按定义装配出可运行的智能体。
     *
     * @param spec 智能体定义
     * @param context 装配上下文
     * @return 智能体句柄（平台类型）；无框架实现时为一个「不可用」的句柄
     * @throws IllegalArgumentException 定义缺少身份标识时抛出
     * @throws RuntimeException 装配失败（依赖缺失、能力冲突、未注册等）时抛出
     */
    public AgentHandle assemble(AgentSpec spec, CapabilityContext context) {
        return assemble(spec, null, context);
    }

    /**
     * 按「声明式定义 + 代码式补充」装配出可运行的智能体。
     *
     * <p><b>混合装配只有这一条通路</b>：本方法先把声明式定义与代码式补充
     * <b>合并成一份定义</b>（{@link SpecMerger#merge}），
     * 再把<b>合并后那一份</b>交给注册表 ——
     * 与纯声明式装配走的是<b>同一个</b> {@code registry.assemble} 调用。
     *
     * <p><b>因此代码补充的能力不会绕过装配期检测</b>：
     * 依赖缺失、能力冲突、拓扑排序全部在合并后的完整能力集合上进行，
     * 代码补充的能力与声明式能力<b>同等参与</b>。
     *
     * @param spec       声明式定义
     * @param supplement 代码式补充（可为空）
     * @param context    装配上下文
     * @return 智能体句柄（平台类型）
     * @throws IllegalArgumentException 定义缺少身份标识时抛出
     * @throws RuntimeException 装配失败（依赖缺失、能力冲突、未注册等）时抛出
     */
    public AgentHandle assemble(
            AgentSpec spec, CodeSpecSupplement supplement, CapabilityContext context) {
        if (spec == null) {
            throw new IllegalArgumentException("智能体定义不能为空");
        }
        if (context == null) {
            throw new IllegalArgumentException("装配上下文不能为空");
        }

        // ① 合并声明式与代码式 —— 装配器面对的始终是一份完整定义。
        AgentSpec merged = SpecMerger.merge(spec, supplement);
        if (merged == null) {
            throw new IllegalArgumentException("智能体定义不能为空");
        }

        // 无标识的智能体无法被审计 —— 那是定义错误，明确拒绝而非静默用 null
        Metadata metadata = merged.metadata();
        String agentId = metadata == null ? null : metadata.name();
        if (agentId == null || agentId.isBlank()) {
            throw new IllegalArgumentException("智能体定义缺少身份标识（metadata.name）");
        }

        CapabilityAssembly assembly;
        try {
            // ② 注册表完成能力校验、排序与装配（含 BASE 片段注入与身份写入）
            assembly = registry.assemble(merged, context);
        } catch (RuntimeException exception) {
            // ③ 失败路径：留下失败记录，不产出成功快照
            recordFailure(agentId, context, exception);
            throw exception;
        }

        // ④ 按固定优先级合成系统提示词并写入构建器
        AgentBuilder builder = assembly.builder();
        String systemPrompt = new PromptComposer(assembly.promptFragments()).render();
        builder.sysPrompt(systemPrompt);

        // ⑤ 产出智能体句柄
        HarnessAgentFacade facade = HarnessAgentFacade.create(builder);

        // ⑥ 产出审计快照（快照记的是合并后的实际生效能力集合）
        saveSnapshot(merged, agentId, context, assembly);

        return facade.build();
    }

    /**
     * 保存装配快照。
     *
     * <p>字段来源：
     * <ul>
     *   <li>{@code agentId} —— 定义的身份元数据中的名称；</li>
     *   <li>{@code specVersion} —— 定义的身份元数据中的版本；</li>
     *   <li>{@code enabledCapabilities} —— 本次装配进来的能力标识集合；</li>
     *   <li>{@code effectiveModel} —— 定义中生效的模型标识
     *       （<b>不含</b>降级模型 —— 降级是运行期的兜底，不是装配期生效的模型）；</li>
     *   <li>{@code timeouts} —— 执行超时（{@code execution}）与会话超时（{@code session}）；</li>
     *   <li>{@code assembledAt} —— 装配时刻；</li>
     *   <li>{@code portResolutions} —— 本次装配的端口解析结果 ——
     *       快照据此记录每个端口的落点，<b>降级事实因此显式可见</b>；</li>
     *   <li>{@code portBindings} —— 本次装配的端口绑定结果 ——
     *       快照据此记录「端口选中的实现接到了能力侧哪个落点」，
     *       与解析结果合起来构成完整的可追溯性。</li>
     * </ul>
     *
     * @param spec 智能体定义
     * @param agentId 智能体标识
     * @param context 装配上下文
     * @param assembly 装配结果
     */
    private void saveSnapshot(
            AgentSpec spec, String agentId, CapabilityContext context, CapabilityAssembly assembly) {
        AssemblySnapshotStore store = context.snapshotStore();
        Metadata metadata = spec.metadata();
        Set<String> capabilityIds = new LinkedHashSet<>();
        for (var capability : assembly.capabilities()) {
            capabilityIds.add(capability.id());
        }
        store.save(new AssemblySnapshot(
                agentId,
                metadata == null ? null : metadata.version(),
                capabilityIds,
                effectiveModel(spec),
                timeouts(spec),
                Instant.now(clock),
                assembly.portResolutions(),
                assembly.portBindings()));
    }

    /**
     * 记录装配失败。
     *
     * @param agentId 智能体标识
     * @param context 装配上下文
     * @param exception 失败异常
     */
    private void recordFailure(String agentId, CapabilityContext context, RuntimeException exception) {
        AssemblySnapshotStore store = context.snapshotStore();
        store.recordFailure(new AssemblyFailure(
                agentId,
                exception.getMessage() == null ? exception.getClass().getName() : exception.getMessage(),
                Instant.now(clock)));
    }

    /**
     * 解析实际生效的模型标识。
     *
     * <p>取定义中的主模型标识。降级模型<b>不</b>计入 ——
     * 它是运行期发生故障后才启用的兜底，不是本次装配实际生效的模型。
     *
     * @param spec 智能体定义
     * @return 模型标识；未声明时为 {@code null}
     */
    private static String effectiveModel(AgentSpec spec) {
        ModelSpec model = spec.model();
        return model == null ? null : model.model();
    }

    /**
     * 解析各项超时设定。
     *
     * <p>键名固定为 {@code execution}（模型执行超时）与 {@code session}（会话超时），
     * 值均为 {@link Duration}。未设上限的项不出现在映射中。
     *
     * @param spec 智能体定义
     * @return 超时设定
     */
    private static Map<String, Duration> timeouts(AgentSpec spec) {
        Map<String, Duration> timeouts = new LinkedHashMap<>();
        ModelSpec model = spec.model();
        if (model != null && model.executionTimeout() != null) {
            timeouts.put("execution", Duration.ofMillis(model.executionTimeout()));
        }
        SessionPolicy sessionPolicy = spec.sessionPolicy();
        if (sessionPolicy != null && sessionPolicy.timeout() != null) {
            timeouts.put("session", Duration.ofMillis(sessionPolicy.timeout()));
        }
        return timeouts;
    }
}
