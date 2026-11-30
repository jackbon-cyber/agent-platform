package io.github.itaudio.agentplatform.core.capability.port;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 端口绑定器注册表 —— 管理<b>从端口到能力侧的桥接策略</b>。
 *
 * <p><b>它承载的是哪 15 个？</b>：
 * 15 个端口中，有 8 个在装配期需要桥接到能力侧：
 * <ul>
 *   <li>{@code knowledge.retriever} → {@code KnowledgeProviderRegistry}（需契约桥接）；</li>
 *   <li>{@code memory.semantic} → {@code LongTermStoreRegistry}（直接绑定）；</li>
 *   <li>{@code orchestration.mcp} → {@code McpToolInvokerRegistry}（直接绑定）；</li>
 *   <li>{@code security.threat} → {@code SkillScannerRegistry}（需契约桥接）；</li>
 *   <li>{@code message.bus} → {@code MessageBusRegistry}（直接绑定）；</li>
 *   <li>{@code loop.task.table} → {@code LoopTaskTableRegistry}（直接绑定）；</li>
 *   <li>{@code loop.git.platform} → {@code LoopGitPlatformRegistry}（直接绑定）；</li>
 *   <li>{@code model.provider} → 框架模型注册表（由 {@code ModelAssemblyWiring} 负责）。</li>
 * </ul>
 * 其余 9 个端口在能力层无落点 —— 它们供评测流程、部署编排、配置中心等
 * <b>非智能体运行期</b>路径使用，不挂在任何智能体运行期能力上。
 * 「能力层无落点」不是缺陷：能力侧的落点是「智能体运行期会用到的那个注册表」，
 * 而不是「所有注册表」。
 *
 * <p><b>为什么绑定器需要注册表</b>：
 * 新增端口时不改 {@code DefaultCapabilityWiring}，而是在本注册表加一条记录 ——
 * 这是<b>开闭原则</b>在架构层面的应用。
 *
 * <p><b>零技术栈</b>：本类只用 JDK 类型。
 */
public final class CapabilityPortBinderRegistry {

    /** 端口标识 → 绑定器的映射。 */
    private final Map<String, CapabilityPortBinder> binders = new LinkedHashMap<>();

    /**
     * 创建一个包含<b>所有已知端口绑定器</b>的注册表。
     *
     * @return 预填充的注册表
     */
    public static CapabilityPortBinderRegistry createDefault() {
        CapabilityPortBinderRegistry registry = new CapabilityPortBinderRegistry();
        registry.registerBinder(new KnowledgeRetrieverPortBinder());
        registry.registerBinder(new SemanticMemoryPortBinder());
        registry.registerBinder(new ModelProviderPortBinder());
        registry.registerBinder(new McpToolInvokerPortBinder());
        registry.registerBinder(new ThreatScannerPortBinder());
        registry.registerBinder(new MessageBusPortBinder());
        registry.registerBinder(new LoopTaskTablePortBinder());
        registry.registerBinder(new LoopGitPlatformPortBinder());
        return registry;
    }

    /**
     * 注册一个绑定器。
     *
     * @param binder 绑定器；不可为 {@code null}
     * @throws IllegalArgumentException 绑定器为 {@code null} 时抛出
     */
    public void registerBinder(CapabilityPortBinder binder) {
        if (binder == null) {
            throw new IllegalArgumentException("端口绑定器不能为空");
        }
        binders.put(binder.portId(), binder);
    }

    /**
     * 返回给定端口的绑定器。
     *
     * @param portId 端口标识
     * @return 绑定器；不存在时返回空
     */
    public Optional<CapabilityPortBinder> binderOf(String portId) {
        if (portId == null || portId.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(binders.get(portId.trim()));
    }

    /**
     * 返回全部绑定器。
     *
     * @return 绑定器列表
     */
    public List<CapabilityPortBinder> allBinders() {
        return List.copyOf(binders.values());
    }
}
