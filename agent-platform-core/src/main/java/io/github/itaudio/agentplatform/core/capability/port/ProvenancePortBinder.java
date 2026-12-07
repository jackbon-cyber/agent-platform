package io.github.itaudio.agentplatform.core.capability.port;

import io.github.itaudio.agentplatform.core.capability.mindstate.ProvenanceRegistry;
import io.github.itaudio.agentplatform.spi.mindstate.ProvenancePort;
import io.github.itaudio.agentplatform.spi.port.PortResolution;
import io.github.itaudio.agentplatform.spec.PortImplementationIds;
import java.util.Optional;
import java.util.Set;

/**
 * 溯源端口的绑定器 —— 把 {@code memory.provenance} 端口接到
 * 平台侧的<b>溯源存储注册表</b>。
 *
 * <p><b>直接绑定的原因</b>：
 * {@link ProvenancePort} 就是平台内部登记溯源关系的契约，
 * 不需要契约桥接 ——
 * 实现实例登记进 {@link ProvenanceRegistry} 即可。
 *
 * <p><b>为什么与心智状态分开成两个绑定器</b>：
 * 两者的<b>故障域不同</b> ——
 * 溯源写入失败不应让心智状态的读写一起不可用。
 * 分开绑定让两个落点各自可独立降级。
 *
 * <p><b>零技术栈</b>：本类只用 JDK 类型与平台自身的契约。
 */
public final class ProvenancePortBinder implements CapabilityPortBinder {

    /** 能力侧落点描述 —— 用于绑定结果记录。 */
    public static final String BINDING_TARGET = "溯源存储注册表";

    /** 能力标识 —— 溯源存储是部署级设施，不归属某个具体能力。 */
    public static final String CAPABILITY_ID = "memory.provenance";

    @Override
    public String portId() {
        return ProvenancePort.PORT_ID;
    }

    @Override
    public Set<String> supportedConfigValues() {
        return PortImplementationIds.ofPort(ProvenancePort.PORT_ID);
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
        Optional<ProvenanceRegistry> registry = context.registry(ProvenanceRegistry.class);
        if (registry.isEmpty()) {
            // 没有注册表就没有落点 —— 不报错，但也确实没接上。
            return Optional.empty();
        }
        Optional<Object> instance = context.supplyInstance(resolution.implementationId());
        if (instance.isEmpty()) {
            return Optional.empty();
        }
        if (!(instance.get() instanceof ProvenancePort store)) {
            throw new IllegalStateException(
                    "溯源端口的实现类型不符: " + resolution.implementationId()
                            + "（期望 " + ProvenancePort.class.getSimpleName()
                            + "，实际 " + instance.get().getClass().getSimpleName() + "）");
        }
        ProvenanceRegistry target = registry.get();
        target.register(resolution.implementationId(), store);
        target.registerDeploymentDefault(store);
        return Optional.of(PortBindingResult.of(resolution, CAPABILITY_ID, BINDING_TARGET));
    }
}
