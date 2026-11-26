package io.github.itaudio.agentplatform.core.capability.port;

import io.github.itaudio.agentplatform.core.capability.memory.LongTermMemoryCapability;
import io.github.itaudio.agentplatform.core.capability.memory.LongTermStoreRegistry;
import io.github.itaudio.agentplatform.spi.memory.SemanticMemoryStorePort;
import io.github.itaudio.agentplatform.spi.port.PortResolution;
import io.github.itaudio.agentplatform.spec.PortImplementationIds;
import java.util.Optional;
import java.util.Set;

/**
 * 语义记忆端口的绑定器 —— 把 {@code memory.semantic} 端口接到
 * {@code LongTermMemoryCapability} 的记忆存储注册表。
 *
 * <p><b>直接绑定的原因</b>：
 * {@link SemanticMemoryStorePort} 本身就是继承自 {@link io.github.itaudio.agentplatform.spi.memory.LongTermStore}
 * 的能力侧契约 ——
 * 从设计上「它已经是」能力要用的东西，
 * 只需要<b>把实例注册进能力的注册表</b>，不必做契约桥接。
 *
 * <p><b>能力侧标识</b>：直接使用端口实现标识（无前缀），
 * 例如 {@code memory.semantic.pgvector}。
 *
 * <p><b>零技术栈</b>：本类只用 JDK 类型与平台自身的契约。
 */
public final class SemanticMemoryPortBinder implements CapabilityPortBinder {

    /** 能力侧落点描述 —— 用于绑定结果记录。 */
    public static final String BINDING_TARGET = "长期记忆存储注册表";

    @Override
    public String portId() {
        return SemanticMemoryStorePort.PORT_ID;
    }

    @Override
    public Set<String> supportedConfigValues() {
        return PortImplementationIds.ofPort(SemanticMemoryStorePort.PORT_ID);
    }

    @Override
    public Optional<PortBindingResult> bind(
            PortResolution resolution, PortBindingContext context) {
        if (resolution == null) {
            throw new IllegalArgumentException("端口解析结果不能为空");
        }
        if (context == null) {
            throw new IllegalArgumentException("端口绑定上下文不能为空");
        }
        Optional<LongTermStoreRegistry> registry = context.registry(LongTermStoreRegistry.class);
        if (registry.isEmpty()) {
            // 没有注册表就没有落点 —— 不报错，但也确实没接上。
            return Optional.empty();
        }
        Optional<Object> instance = context.supplyInstance(resolution.implementationId());
        if (instance.isEmpty()) {
            return Optional.empty();
        }
        if (!(instance.get() instanceof SemanticMemoryStorePort store)) {
            throw new IllegalStateException(
                    "语义记忆端口的实现类型不符: " + resolution.implementationId()
                            + "（期望 " + SemanticMemoryStorePort.class.getSimpleName()
                            + "，实际 " + instance.get().getClass().getSimpleName() + "）");
        }
        LongTermStoreRegistry target = registry.get();
        // 登记为<b>部署级默认存储</b>，而不是又一个普通存储 ——
        // 能力配置 store 的取值域是封闭枚举，
        // 端口实现标识写不进那个枚举；
        // 因此它必须占据中性槽位，
        // 让「部署配置选了 pgvector」在运行期真的生效。
        target.registerDeploymentDefault(store);
        return Optional.of(PortBindingResult.of(
                resolution, LongTermMemoryCapability.CAPABILITY_ID, BINDING_TARGET));
    }
}
