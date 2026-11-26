package io.github.itaudio.agentplatform.core.registry;

import io.github.itaudio.agentplatform.spi.audit.AssemblySnapshotStore;
import io.github.itaudio.agentplatform.spi.capability.CapabilityAudit;
import io.github.itaudio.agentplatform.spi.capability.CapabilityContext;
import io.github.itaudio.agentplatform.spi.prompt.PromptFragment;
import io.github.itaudio.agentplatform.spi.prompt.PromptPriority;
import io.github.itaudio.agentplatform.spec.AgentSpec;
import java.util.ArrayList;
import java.util.List;

/**
 * 测试用的能力上下文替身。
 *
 * <p>它实现契约层的 {@link CapabilityContext}，并在此处提供一段最简的
 * 片段收集实现，供注册表测试观察能力贡献行为。
 */
final class TestContexts {

    private TestContexts() {
    }

    /**
     * 创建一个根上下文。
     *
     * @param spec 定义
     * @return 根上下文
     */
    static CapabilityContext root(AgentSpec spec) {
        return root(spec, new NoopAudit(), null);
    }

    /**
     * 创建一个根上下文。
     *
     * @param spec 定义
     * @param audit 审计出口
     * @param store 快照存储
     * @return 根上下文
     */
    static CapabilityContext root(AgentSpec spec, CapabilityAudit audit, AssemblySnapshotStore store) {
        return new SimpleContext(spec, "tenant-1", audit, store, null, new ArrayList<>());
    }

    /**
     * 极简的上下文实现：委托给父上下文，共享片段列表。
     */
    static final class SimpleContext implements CapabilityContext {

        /** 定义。 */
        private final AgentSpec spec;

        /** 租户标识。 */
        private final String tenantId;

        /** 审计出口。 */
        private final CapabilityAudit audit;

        /** 快照存储。 */
        private final AssemblySnapshotStore snapshotStore;

        /** 归属能力标识。 */
        private final String capabilityId;

        /** 片段收集列表（与父上下文共享同一实例）。 */
        private final List<PromptFragment> fragments;

        SimpleContext(
                AgentSpec spec,
                String tenantId,
                CapabilityAudit audit,
                AssemblySnapshotStore snapshotStore,
                String capabilityId,
                List<PromptFragment> fragments) {
            this.spec = spec;
            this.tenantId = tenantId;
            this.audit = audit;
            this.snapshotStore = snapshotStore;
            this.capabilityId = capabilityId;
            this.fragments = fragments;
        }

        @Override
        public AgentSpec spec() {
            return spec;
        }

        @Override
        public String tenantId() {
            return tenantId;
        }

        @Override
        public CapabilityAudit audit() {
            return audit;
        }

        @Override
        public AssemblySnapshotStore snapshotStore() {
            return snapshotStore == null ? AssemblySnapshotStore.noop() : snapshotStore;
        }

        @Override
        public String capabilityId() {
            return capabilityId;
        }

        @Override
        public void contributePrompt(PromptPriority priority, String content) {
            if (content == null || content.isBlank()) {
                return;
            }
            fragments.add(new PromptFragment(priority, content));
        }

        @Override
        public List<PromptFragment> promptFragments() {
            return List.copyOf(fragments);
        }

        @Override
        public CapabilityContext child(String childCapabilityId) {
            return new SimpleContext(spec, tenantId, audit, snapshotStore, childCapabilityId, fragments);
        }
    }

    /** 什么都不做的审计出口。 */
    static final class NoopAudit implements CapabilityAudit {

        @Override
        public void record(String action, String detail) {
            // 测试替身不记录
        }
    }
}
