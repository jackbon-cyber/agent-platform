package io.github.itaudio.agentplatform.core.capability.port;

import io.github.itaudio.agentplatform.core.capability.knowledge.KnowledgeProviderRegistry;
import io.github.itaudio.agentplatform.core.capability.memory.LongTermStoreRegistry;
import io.github.itaudio.agentplatform.core.port.DefaultPortRegistry;
import io.github.itaudio.agentplatform.spi.port.PortRegistry;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * 端口绑定上下文的<b>装配期实现</b>。
 *
 * <p><b>它汇聚的三件事</b>：
 * <ul>
 *   <li>端口实例来源（{@code PortRegistry}）；</li>
 *   <li>能力侧注册表集合（按类型键取）；</li>
 *   <li>绑定结果的<b>审计收集</b>。</li>
 * </ul>
 *
 * <p><b>为什么绑定结果要收集</b>：
 * 装配快照需要记录「哪个端口被接到能力侧的哪个落点」。
 * 收集到这里，装配完毕后一并写进快照。
 *
 * <p><b>零技术栈</b>：本类只用 JDK 类型与平台自身的契约。
 */
public final class DefaultPortBindingContext implements PortBindingContext {

    /** 端口注册表 —— 实例供给来源。 */
    private final PortRegistry portRegistry;

    /** 能力侧注册表映射 —— 按类型存取。 */
    private final Map<Class<?>, Object> registries = new LinkedHashMap<>();

    /** 绑定结果审计日志。 */
    private final java.util.List<PortBindingResult> bindingResults = new java.util.ArrayList<>();

    /**
     * 以端口注册表构造绑定上下文。
     *
     * @param portRegistry 端口注册表；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public DefaultPortBindingContext(PortRegistry portRegistry) {
        if (portRegistry == null) {
            throw new IllegalArgumentException("端口注册表不能为空");
        }
        this.portRegistry = portRegistry;
    }

    @Override
    public PortRegistry portRegistry() {
        return portRegistry;
    }

    @Override
    public Optional<Object> supplyInstance(String implementationId) {
        if (implementationId == null || implementationId.isBlank()) {
            return Optional.empty();
        }
        // 实例供给是**装配期设施**，不属于 SPI 契约 ——
        // SPI 层不得出现返回 Object 的擦除访问器（见 SpiPurityTest）。
        // 因此这里做类型探测：只有平台自带的注册表带供给能力，
        // 第三方自定义注册表没有供给时自然返回空。
        if (!(this.portRegistry instanceof io.github.itaudio.agentplatform.core.port.DefaultPortRegistry)) {
            return Optional.empty();
        }
        try {
            io.github.itaudio.agentplatform.core.port.DefaultPortRegistry defaultRegistry = 
                (io.github.itaudio.agentplatform.core.port.DefaultPortRegistry) this.portRegistry;
            return Optional.of(defaultRegistry.supplyInstance(implementationId.trim()));
        } catch (RuntimeException ex) {
            // 实例供给失败 ——
            // 可能是「实现不存在」或「供给时出错」两种情况。
            // 两种情况下都返回空，让上层决定是否报错。
            // （上层的做法通常是「不绑定但记录」或「报错并记录降级」。）
            return Optional.empty();
        }
    }

    @Override
    public <T> Optional<T> registry(Class<T> registryType) {
        if (registryType == null) {
            return Optional.empty();
        }
        Object registry = registries.get(registryType);
        if (registry == null) {
            return Optional.empty();
        }
        if (!registryType.isInstance(registry)) {
            return Optional.empty();
        }
        return Optional.of(registryType.cast(registry));
    }

    /**
     * 注册一个能力侧注册表。
     *
     * @param registryType 注册表类型
     * @param registry     注册表实例
     * @param <T>          注册表类型
     */
    public <T> void registerRegistry(Class<T> registryType, T registry) {
        if (registryType == null || registry == null) {
            return;
        }
        registries.put(registryType, registry);
    }

    /**
     * 把能力侧落点集合中的全部注册表登记进本上下文。
     *
     * <p><b>为什么需要这一步</b>：
     * 能力侧注册表由 {@code DefaultCapabilityWiring} 创建，
     * 而绑定器需要经 {@link PortBindingContext#registry(Class)} 取到它们 ——
     * 本方法是把「装配期创建出来的落点」与「绑定器看得见的落点」接上的那一步。
     *
     * @param targets 能力侧落点集合；不可为 {@code null}
     * @throws IllegalArgumentException 参数为 {@code null} 时抛出
     */
    public void registerInto(CapabilitySideTargets targets) {
        if (targets == null) {
            throw new IllegalArgumentException("能力侧落点集合不能为空");
        }
        for (Class<?> registryType : targets.registeredTargetTypes()) {
            registerTargetOf(targets, registryType);
        }
    }

    /**
     * 登记单个能力侧落点 —— 按类型取出后写入本上下文。
     *
     * <p><b>为什么单独提取</b>：
     * {@code registerRegistry} 的类型参数是 {@code <T>}，
     * 而落点集合返回的是通配符类型的 {@code Class<?>} ——
     * 直接调用会因类型推断失败。单独提取后，
     * 泛型在方法内部被约束为 {@code Object}，调用得以成立。
     *
     * @param targets      能力侧落点集合
     * @param registryType 注册表类型
     */
    private <T> void registerTargetOf(CapabilitySideTargets targets, Class<T> registryType) {
        targets.find(registryType).ifPresent(registry -> registerRegistry(registryType, registry));
    }

    /**
     * 记录一条绑定结果。
     *
     * @param result 绑定结果；不可为 {@code null}
     */
    public void recordBindingResult(PortBindingResult result) {
        if (result != null) {
            bindingResults.add(result);
        }
    }

    /**
     * 返回本次装配的<b>全部绑定结果</b>。
     *
     * @return 绑定结果列表
     */
    public java.util.List<PortBindingResult> allBindingResults() {
        return java.util.List.copyOf(bindingResults);
    }

    /**
     * 返回本次装配中<b>绑定成功</b>的结果。
     *
     * @return 成功绑定结果列表
     */
    public java.util.List<PortBindingResult> successfulBindings() {
        return bindingResults.stream()
                .collect(java.util.stream.Collectors.toUnmodifiableList());
    }
}
