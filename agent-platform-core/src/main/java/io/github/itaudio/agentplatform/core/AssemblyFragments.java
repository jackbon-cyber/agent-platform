package io.github.itaudio.agentplatform.core;

import io.github.itaudio.agentplatform.spi.capability.CapabilityAudit;
import io.github.itaudio.agentplatform.spi.capability.CapabilityContext;
import io.github.itaudio.agentplatform.spi.prompt.PromptFragment;
import io.github.itaudio.agentplatform.spi.prompt.PromptPriority;
import io.github.itaudio.agentplatform.spec.AgentSpec;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 装配片段域 —— 一次装配的上下文视图与提示词片段收集器。
 *
 * <p>它是<b>注册表独占</b>的装配域：{@code DefaultCapabilityRegistry} 在每次
 * {@code assemble} 调用时创建<b>全新</b>的实例，并把能力看到的上下文
 * 全部换成它的子视图 —— 能力永远见不到调用方传入的原始上下文，
 * 也永远见不到上一次装配的片段。
 *
 * <p><b>为什么它是一个具体类而不是接口</b>：本类型是 core 模块<b>内部</b>的协作者，
 * 由注册表<b>明确构造并持有</b>，不存在"靠 {@code instanceof} 嗅探被包装对象
 * 碰巧实现了某接口"的隐含约定 —— 那会让同一份定义经不同入口得到不同的结果。
 *
 * <p><b>片段收集域是每次装配独立的</b>：同一份定义连续装配两次不会累积片段。
 * {@link #child(String)} 派生的子视图<b>共享</b>本域的片段列表
 * （否则子上下文贡献的片段会丢失），但携带自身的 {@link #capabilityId()}。
 *
 * <p><b>片段顺序是确定性的（§10.4 修复）</b>：
 * 片段按 {@code (优先级, 贡献能力标识, 能力内序号)} 三元组排序 ——
 * <ul>
 *   <li>不同能力贡献同一优先级片段时（如 {@code memory.working} 与
 *       {@code memory.episodic} 都贡献 {@code WORKING_MEMORY}），
 *       它们的相对次序由<b>能力标识的字典序</b>决定，
 *       <b>与能力的注册顺序、装配顺序无关</b>；</li>
 *   <li>同一能力贡献多个同优先级片段时，保持其贡献的先后次序 ——
 *       那是能力内部的语义（如同一条能力注入多段记忆），不是排序自由度。</li>
 * </ul>
 * <b>为什么必须如此</b>：{@code PromptComposer} 的契约明确要求
 * 「合成结果 SHALL NOT 受能力的装配顺序或注册顺序影响」。
 * 若片段以到达顺序进入合成器，同优先级的两段内容就会随注册顺序漂移 ——
 * 同一份定义在两次部署（注册顺序不同）里会产出<b>不同的系统提示词</b>。
 */
public final class AssemblyFragments implements CapabilityContext {

    /** 被包装的外部上下文 —— 定义、租户、审计与快照存储的来源。 */
    private final CapabilityContext delegate;

    /** 智能体定义。 */
    private final AgentSpec spec;

    /** 本次装配的片段列表；子视图共享同一实例。 */
    private final List<ContributedFragment> fragments;

    /**
     * 贡献能力标识 → 该能力已贡献的片段数 —— 用于给出能力内的稳定序号。
     *
     * <p><b>不是 {@code final}</b>：顶层域与子视图必须<b>共享同一个</b>计数表 ——
     * 能力内序号要在整个装配域范围内唯一。
     * 用「共享可变引用」表达这一点，比在两个构造器里各建一张表更不容易出错。
     */
    private final Map<String, Integer> contributionCounts;

    /** 归属能力标识；顶层装配域为 {@code null}。 */
    private final String capabilityId;

    /**
     * 构造顶层装配域。
     *
     * @param delegate 被包装的外部上下文
     * @param spec 智能体定义
     */
    public AssemblyFragments(CapabilityContext delegate, AgentSpec spec) {
        this.delegate = delegate;
        this.spec = spec;
        this.fragments = new ArrayList<>();
        this.contributionCounts = new LinkedHashMap<>();
        this.capabilityId = null;
    }

    /**
     * 构造子装配域，共享父域的片段列表。
     *
     * @param parent 父装配域
     * @param capabilityId 归属能力标识
     */
    private AssemblyFragments(AssemblyFragments parent, String capabilityId) {
        this.delegate = parent.delegate;
        this.spec = parent.spec;
        this.fragments = parent.fragments;
        // <b>为什么共享同一个计数表</b>：能力内序号必须在**整个装配域**范围内唯一，
        // 否则同一能力在子视图里贡献的片段会拿到与父视图重复的序号，
        // 排序键就不再能区分它们。共享引用而非各自持有 —— 计数表本身是可变的。
        this.contributionCounts = parent.contributionCounts;
        this.capabilityId = capabilityId;
    }

    @Override
    public AgentSpec spec() {
        return spec;
    }

    @Override
    public String tenantId() {
        return delegate.tenantId();
    }

    @Override
    public CapabilityAudit audit() {
        return delegate.audit();
    }

    @Override
    public io.github.itaudio.agentplatform.spi.audit.AssemblySnapshotStore snapshotStore() {
        return delegate.snapshotStore();
    }

    @Override
    public String capabilityId() {
        return capabilityId;
    }

    @Override
    public void contributePrompt(PromptPriority priority, String content) {
        if (priority == null || content == null || content.isBlank()) {
            return;
        }
        // 顶层域（capabilityId 为 null）的片段排在同优先级的其它片段之前 ——
        // 例如注册表注入的 BASE 片段。它与能力标识互不冲突。
        String contributor = capabilityId == null ? "" : capabilityId;
        int sequence = contributionCounts.merge(contributor, 1, Integer::sum) - 1;
        fragments.add(new ContributedFragment(
                new PromptFragment(priority, content), contributor, sequence));
    }

    @Override
    public List<PromptFragment> promptFragments() {
        // 按 (优先级, 贡献能力标识, 能力内序号) 排序 ——
        // 排序键完全由片段自身决定，与能力的注册顺序、装配顺序无关。
        List<ContributedFragment> ordered = new ArrayList<>(fragments);
        ordered.sort(Comparator
                .comparingInt((ContributedFragment fragment) -> fragment.priorityOrder())
                .thenComparing(ContributedFragment::contributor)
                .thenComparingInt(ContributedFragment::sequence));
        List<PromptFragment> result = new ArrayList<>(ordered.size());
        for (ContributedFragment fragment : ordered) {
            result.add(fragment.fragment());
        }
        return List.copyOf(result);
    }

    /**
     * 派生归属于指定能力的子视图。
     *
     * @param capabilityId 能力标识
     * @return 子视图
     * @throws IllegalArgumentException 能力标识为 {@code null} 或空白时抛出
     */
    @Override
    public CapabilityContext child(String capabilityId) {
        if (capabilityId == null || capabilityId.isBlank()) {
            throw new IllegalArgumentException("子上下文的能力标识不能为空");
        }
        return new AssemblyFragments(this, capabilityId);
    }

    /**
     * 带归属信息的片段 —— 排序键的来源。
     *
     * @param fragment 片段本体
     * @param contributor 贡献能力标识；顶层域为空串
     * @param sequence 该能力内的贡献序号
     */
    private record ContributedFragment(
            PromptFragment fragment, String contributor, int sequence) {

        /**
         * 返回片段的优先级序号。
         *
         * @return 优先级序号
         */
        int priorityOrder() {
            return fragment.priority().order();
        }
    }
}
