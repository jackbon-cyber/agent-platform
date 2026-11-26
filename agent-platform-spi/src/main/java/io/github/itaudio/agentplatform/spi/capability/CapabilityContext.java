package io.github.itaudio.agentplatform.spi.capability;

import io.github.itaudio.agentplatform.spi.audit.AssemblySnapshotStore;
import io.github.itaudio.agentplatform.spi.prompt.PromptFragment;
import io.github.itaudio.agentplatform.spi.prompt.PromptPriority;
import io.github.itaudio.agentplatform.spec.AgentSpec;
import java.util.List;

/**
 * 能力执行上下文，封装当前智能体定义、租户信息与审计记录。
 *
 * <p>能力<b>不直接改写</b>最终系统提示词，而是经 {@link #contributePrompt(PromptPriority, String)}
 * 贡献片段，由合成器按固定优先级统一渲染 ——
 * 这样合成结果只取决于片段内容与固定顺序，不受装配顺序影响。
 *
 * <p>片段收集域是<b>每次装配独立</b>的：同一份定义连续装配两次不会累积片段。
 * {@link #child(String)} 派生的子上下文<b>共享</b>父上下文的收集域
 * （否则子上下文贡献的片段会丢失），但携带自己的能力标识以便识别。
 */
public interface CapabilityContext {

    /**
     * 返回当前智能体定义。
     *
     * @return 智能体定义
     */
    AgentSpec spec();

    /**
     * 返回租户标识。
     *
     * @return 租户标识
     */
    String tenantId();

    /**
     * 返回动作明细审计出口。
     *
     * @return 审计出口
     */
    CapabilityAudit audit();

    /**
     * 返回装配快照存储通道。
     *
     * <p>默认返回 {@link AssemblySnapshotStore#noop()}（空操作）——
     * 调用方无需判空：审计要么真的记、要么显式空操作，
     * 不存在"悄悄不记"的隐式分支。
     *
     * @return 快照存储；默认为空操作存储
     */
    default AssemblySnapshotStore snapshotStore() {
        return AssemblySnapshotStore.noop();
    }

    /**
     * 返回当前上下文归属的能力标识。
     *
     * <p>顶层装配域的标识为 {@code null}（它不属于任何单一能力）；
     * 由 {@link #child(String)} 派生的子上下文返回其所属能力标识。
     *
     * <p>默认返回 {@code null} —— 多数上下文没有归属能力，
     * 不必为此强制每个实现者都写一遍无意义的返回。
     *
     * @return 能力标识；顶层上下文为 {@code null}
     */
    default String capabilityId() {
        return null;
    }

    /**
     * 贡献一段提示词片段。
     *
     * <p>片段内容为空白时视为无贡献，被静默忽略，不产生空行占位。
     *
     * @param priority 片段优先级
     * @param content 片段内容
     */
    void contributePrompt(PromptPriority priority, String content);

    /**
     * 返回本次装配已收集到的全部提示词片段，按贡献先后排列。
     *
     * @return 提示词片段列表
     */
    List<PromptFragment> promptFragments();

    /**
     * 创建归属于指定能力的子上下文。
     *
     * <p>子上下文与父上下文<b>共享</b>片段收集域与审计出口，
     * 但携带自身的 {@link #capabilityId()} 以便能力实现识别归属。
     *
     * @param capabilityId 能力标识
     * @return 子上下文
     */
    CapabilityContext child(String capabilityId);
}
