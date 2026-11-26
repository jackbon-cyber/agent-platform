package io.github.itaudio.agentplatform.runtime;

import io.github.itaudio.agentplatform.spi.audit.AssemblySnapshotStore;
import io.github.itaudio.agentplatform.spi.capability.CapabilityAudit;
import io.github.itaudio.agentplatform.spi.capability.CapabilityContext;
import io.github.itaudio.agentplatform.spi.governance.TenantResolver;
import io.github.itaudio.agentplatform.spi.prompt.PromptFragment;
import io.github.itaudio.agentplatform.spi.prompt.PromptPriority;
import io.github.itaudio.agentplatform.spec.AgentSpec;
import java.util.ArrayList;
import java.util.List;

/**
 * 运行时装配上下文 —— 平台运行期装配智能体时提供的能力上下文。
 *
 * <p><b>为什么要有它</b>：{@code AgentAssembler} 需要一个 {@link CapabilityContext}，
 * 而能力在装配期会从中取租户标识、记审计、贡献提示词片段。
 * 本实现把这三件事各自接到正确的去处：
 * <ul>
 *   <li><b>租户标识</b> —— 来自 {@link TenantResolver}，不是调用方参数；</li>
 *   <li><b>审计</b> —— 接到运行期的动作明细出口；</li>
 *   <li><b>提示词片段</b> —— 由本上下文收集，交给注册表渲染。</li>
 * </ul>
 *
 * <p><b>片段收集域每次装配独立</b>：本类为一次装配新建一个实例，
 * 因此同一份定义连续装配两次不会累积片段。
 */
public final class RuntimeCapabilityContext implements CapabilityContext {

    /** 智能体定义。 */
    private final AgentSpec spec;

    /** 租户解析器。 */
    private final TenantResolver tenantResolver;

    /** 审计出口。 */
    private final CapabilityAudit audit;

    /** 快照存储。 */
    private final AssemblySnapshotStore snapshotStore;

    /** 本次装配收集到的片段。 */
    private final List<PromptFragment> fragments = new ArrayList<>();

    /** 归属能力标识；顶层上下文为 {@code null}。 */
    private final String capabilityId;

    /**
     * 构造顶层装配上下文。
     *
     * @param spec          智能体定义
     * @param tenantResolver 租户解析器
     * @param audit         审计出口
     * @param snapshotStore 快照存储
     */
    public RuntimeCapabilityContext(
            AgentSpec spec,
            TenantResolver tenantResolver,
            CapabilityAudit audit,
            AssemblySnapshotStore snapshotStore) {
        this.spec = spec;
        this.tenantResolver = tenantResolver;
        this.audit = audit == null ? (action, detail) -> { } : audit;
        this.snapshotStore = snapshotStore == null ? AssemblySnapshotStore.noop() : snapshotStore;
        this.capabilityId = null;
    }

    /**
     * 创建一个运行时装配上下文。
     *
     * @param spec           智能体定义
     * @param tenantResolver 租户解析器
     * @return 装配上下文
     */
    public static RuntimeCapabilityContext create(
            AgentSpec spec, TenantResolver tenantResolver) {
        return new RuntimeCapabilityContext(spec, tenantResolver, null, null);
    }

    /**
     * 创建带租户标识的运行时装配上下文。
     *
     * @param spec           智能体定义
     * @param tenantResolver 租户解析器
     * @param audit          审计出口
     * @return 装配上下文
     */
    public static RuntimeCapabilityContext create(
            AgentSpec spec, TenantResolver tenantResolver, CapabilityAudit audit) {
        return new RuntimeCapabilityContext(spec, tenantResolver, audit, null);
    }

    @Override
    public AgentSpec spec() {
        return spec;
    }

    @Override
    public String tenantId() {
        return tenantResolver.currentTenant();
    }

    @Override
    public CapabilityAudit audit() {
        return audit;
    }

    @Override
    public AssemblySnapshotStore snapshotStore() {
        return snapshotStore;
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
        fragments.add(new PromptFragment(priority, content));
    }

    @Override
    public List<PromptFragment> promptFragments() {
        return List.copyOf(fragments);
    }

    @Override
    public CapabilityContext child(String capabilityId) {
        if (capabilityId == null || capabilityId.isBlank()) {
            throw new IllegalArgumentException("子上下文的能力标识不能为空");
        }
        return new ChildContext(this, capabilityId);
    }

    /**
     * 子上下文 —— 与父上下文共享片段收集域，携带自身的能力标识。
     */
    private static final class ChildContext implements CapabilityContext {

        /** 父上下文。 */
        private final RuntimeCapabilityContext parent;

        /** 归属能力标识。 */
        private final String capabilityId;

        /**
         * 构造子上下文。
         *
         * @param parent        父上下文
         * @param capabilityId 归属能力标识
         */
        ChildContext(RuntimeCapabilityContext parent, String capabilityId) {
            this.parent = parent;
            this.capabilityId = capabilityId;
        }

        @Override
        public AgentSpec spec() {
            return parent.spec();
        }

        @Override
        public String tenantId() {
            return parent.tenantId();
        }

        @Override
        public CapabilityAudit audit() {
            return parent.audit();
        }

        @Override
        public AssemblySnapshotStore snapshotStore() {
            return parent.snapshotStore();
        }

        @Override
        public String capabilityId() {
            return capabilityId;
        }

        @Override
        public void contributePrompt(PromptPriority priority, String content) {
            parent.contributePrompt(priority, content);
        }

        @Override
        public List<PromptFragment> promptFragments() {
            return parent.promptFragments();
        }

        @Override
        public CapabilityContext child(String childCapabilityId) {
            if (childCapabilityId == null || childCapabilityId.isBlank()) {
                throw new IllegalArgumentException("子上下文的能力标识不能为空");
            }
            return new ChildContext(parent, childCapabilityId);
        }
    }
}
