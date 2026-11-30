package io.github.itaudio.agentplatform.core.capability.port;

import io.github.itaudio.agentplatform.core.capability.knowledge.KnowledgeProviderRegistry;
import io.github.itaudio.agentplatform.core.capability.loop.LoopGitPlatformRegistry;
import io.github.itaudio.agentplatform.core.capability.loop.LoopTaskTableRegistry;
import io.github.itaudio.agentplatform.core.capability.mcp.McpToolInvokerRegistry;
import io.github.itaudio.agentplatform.core.capability.memory.LongTermStoreRegistry;
import io.github.itaudio.agentplatform.core.capability.message.MessageBusRegistry;
import io.github.itaudio.agentplatform.core.capability.sandbox.SandboxBackendRegistry;
import io.github.itaudio.agentplatform.core.capability.skill.SkillRepositoryRegistry;
import io.github.itaudio.agentplatform.core.capability.skill.SkillScannerRegistry;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 能力侧落点集合 —— 装配期把端口实现接到能力侧时，<b>可写入的目标注册表</b>。
 *
 * <p><b>它解决的是「注册表是局部变量」这个结构性问题</b>：
 * 能力侧有多个注册表（知识检索后端、长期记忆存储、沙箱后端、技能来源），
 * 它们由 {@code DefaultCapabilityWiring} 在构造能力实例时创建 ——
 * 若只作为局部变量存在，端口绑定阶段就<b>够不着</b>它们，
 * 于是「端口解析出的实现」与「能力实际使用的实现」永远是两个东西。
 *
 * <p><b>为什么是「按类型索引」而不是「逐个字段」</b>：
 * 新增一个能力侧注册表时，本类只需新增一条登记，
 * 而不必改动所有消费方 —— 绑定器经
 * {@link PortBindingContext#registry(Class)} 按类型取，
 * 契约面不随注册表数量膨胀。
 *
 * <p><b>为什么本类不做「绑定」动作</b>：
 * 本类只<b>持有落点</b>；绑定由 {@link CapabilityPortBinder} 各司其职 ——
 * 绑定器是策略，本类是基础设施，两者职责不混。
 *
 * <p><b>零技术栈</b>：本类只用 JDK 类型与平台自身的能力侧注册表。
 */
public final class CapabilitySideTargets {

    /** 注册表类型 → 注册表实例。 */
    private final Map<Class<?>, Object> targets = new LinkedHashMap<>();

    /**
     * 登记一个能力侧注册表。
     *
     * <p><b>重复登记同类型时后者覆盖前者</b>：
     * 装配期只登记一次，覆盖意味着「注册表被换掉了」——
     * 那是一次显式的替换，不是配置漂移。
     *
     * @param registryType 注册表类型；不可为 {@code null}
     * @param registry     注册表实例；不可为 {@code null}
     * @param <T>          注册表类型
     * @return 本集合（便于链式登记）
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public <T> CapabilitySideTargets register(Class<T> registryType, T registry) {
        if (registryType == null) {
            throw new IllegalArgumentException("能力侧注册表类型不能为空");
        }
        if (registry == null) {
            throw new IllegalArgumentException("能力侧注册表不能为空");
        }
        targets.put(registryType, registry);
        return this;
    }

    /**
     * 登记知识检索后端注册表。
     *
     * @param registry 知识检索后端注册表；不可为 {@code null}
     * @return 本集合（便于链式登记）
     */
    public CapabilitySideTargets register(KnowledgeProviderRegistry registry) {
        return register(KnowledgeProviderRegistry.class, registry);
    }

    /**
     * 登记长期记忆存储注册表。
     *
     * @param registry 长期记忆存储注册表；不可为 {@code null}
     * @return 本集合（便于链式登记）
     */
    public CapabilitySideTargets register(LongTermStoreRegistry registry) {
        return register(LongTermStoreRegistry.class, registry);
    }

    /**
     * 登记沙箱后端注册表。
     *
     * @param registry 沙箱后端注册表；不可为 {@code null}
     * @return 本集合（便于链式登记）
     */
    public CapabilitySideTargets register(SandboxBackendRegistry registry) {
        return register(SandboxBackendRegistry.class, registry);
    }

    /**
     * 登记技能来源注册表。
     *
     * @param registry 技能来源注册表；不可为 {@code null}
     * @return 本集合（便于链式登记）
     */
    public CapabilitySideTargets register(SkillRepositoryRegistry registry) {
        return register(SkillRepositoryRegistry.class, registry);
    }

    /**
     * 登记 MCP 工具调用器注册表。
     *
     * @param registry MCP 工具调用器注册表；不可为 {@code null}
     * @return 本集合（便于链式登记）
     */
    public CapabilitySideTargets register(McpToolInvokerRegistry registry) {
        return register(McpToolInvokerRegistry.class, registry);
    }

    /**
     * 登记技能安全扫描器注册表。
     *
     * @param registry 技能安全扫描器注册表；不可为 {@code null}
     * @return 本集合（便于链式登记）
     */
    public CapabilitySideTargets register(SkillScannerRegistry registry) {
        return register(SkillScannerRegistry.class, registry);
    }

    /**
     * 登记部署级默认消息总线注册表。
     *
     * <p><b>为什么消息总线也有能力侧落点</b>：
     * 消息总线是<b>部署级</b>设施（不是某个智能体的能力），
     * 但它仍然需要「端口选中的实现被真正用起来」这个闭环 ——
     * 否则 {@code message.bus} 端口就永远停留在「配置写了却不生效」的状态。
     *
     * @param registry 消息总线注册表；不可为 {@code null}
     * @return 本集合（便于链式登记）
     */
    public CapabilitySideTargets register(MessageBusRegistry registry) {
        return register(MessageBusRegistry.class, registry);
    }

    /**
     * 登记部署级默认闭环任务表注册表。
     *
     * <p><b>为什么任务表是部署级设施</b>：
     * 四条 Loop 是<b>四个不同的智能体</b>，但它们共享<b>同一张任务表</b> ——
     * 任务表是它们之间的交接介质。
     * 若任务表按智能体装配，每个智能体都会得到自己的一份，
     * 「交接」就不存在了，闭环退化成四条互不相干的流水线。
     *
     * @param registry 闭环任务表注册表；不可为 {@code null}
     * @return 本集合（便于链式登记）
     */
    public CapabilitySideTargets register(LoopTaskTableRegistry registry) {
        return register(LoopTaskTableRegistry.class, registry);
    }

    /**
     * 登记部署级默认 Git 平台注册表。
     *
     * <p><b>为什么 Git 平台也是部署级设施</b>：
     * 提单与提 MR 的落点由部署决定，不由某个智能体的能力声明决定。
     *
     * @param registry Git 平台注册表；不可为 {@code null}
     * @return 本集合（便于链式登记）
     */
    public CapabilitySideTargets register(LoopGitPlatformRegistry registry) {
        return register(LoopGitPlatformRegistry.class, registry);
    }

    /**
     * 按类型取回登记的注册表。
     *
     * @param registryType 注册表类型
     * @param <T>          注册表类型
     * @return 注册表；未登记时返回空
     */
    public <T> Optional<T> find(Class<T> registryType) {
        if (registryType == null) {
            return Optional.empty();
        }
        Object registry = targets.get(registryType);
        if (registry == null || !registryType.isInstance(registry)) {
            return Optional.empty();
        }
        return Optional.of(registryType.cast(registry));
    }

    /**
     * 返回已登记的注册表类型集合。
     *
     * @return 注册表类型集合
     */
    public Set<Class<?>> registeredTargetTypes() {
        return Set.copyOf(targets.keySet());
    }

    /**
     * 返回已登记的注册表数量。
     *
     * @return 注册表数量
     */
    public int size() {
        return targets.size();
    }
}
