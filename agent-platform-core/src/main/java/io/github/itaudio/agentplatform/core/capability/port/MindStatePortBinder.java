package io.github.itaudio.agentplatform.core.capability.port;

import io.github.itaudio.agentplatform.core.capability.mindstate.MindStateRegistry;
import io.github.itaudio.agentplatform.spi.mindstate.MindStatePort;
import io.github.itaudio.agentplatform.spi.port.PortResolution;
import io.github.itaudio.agentplatform.spec.PortImplementationIds;
import java.util.Optional;
import java.util.Set;

/**
 * 心智状态端口的绑定器 —— 把 {@code memory.mindstate} 端口接到
 * 平台侧的<b>心智状态存储注册表</b>。
 *
 * <p><b>直接绑定的原因</b>：
 * {@link MindStatePort} 就是平台内部读写心智状态的契约，
 * 不需要像检索端口那样做契约桥接 ——
 * 实现实例登记进 {@link MindStateRegistry} 即可。
 *
 * <p><b>为什么绑定落在装配期而不是挂在能力 apply 上</b>：
 * 心智状态存储是<b>部署级</b>设施 ——
 * 智能体定义里写的是「用哪个存储」，而「那个存储实际是哪个实现」
 * 由部署配置决定。
 * 若绑定挂在能力装配上，没声明心智状态能力的智能体就装不上存储，
 * 而部署侧的存储选择也就无处落地。
 *
 * <p><b>降级事实必须一并传递</b>：
 * 端口解析器选中了降级实现时，
 * 降级标记与原因一并登记进注册表 ——
 * 这样「线上跑的是内存态心智状态」这件事在运行期可查，
 * 而不是靠看实现类名猜。
 *
 * <p><b>零技术栈</b>：本类只用 JDK 类型与平台自身的契约。
 */
public final class MindStatePortBinder implements CapabilityPortBinder {

    /** 能力侧落点描述 —— 用于绑定结果记录。 */
    public static final String BINDING_TARGET = "心智状态存储注册表";

    /** 能力标识 —— 心智状态存储是部署级设施，不归属某个具体能力。 */
    public static final String CAPABILITY_ID = "memory.mindstate";

    @Override
    public String portId() {
        return MindStatePort.PORT_ID;
    }

    @Override
    public Set<String> supportedConfigValues() {
        return PortImplementationIds.ofPort(MindStatePort.PORT_ID);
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
        Optional<MindStateRegistry> registry = context.registry(MindStateRegistry.class);
        if (registry.isEmpty()) {
            // 没有注册表就没有落点 —— 不报错，但也确实没接上。
            return Optional.empty();
        }
        Optional<Object> instance = context.supplyInstance(resolution.implementationId());
        if (instance.isEmpty()) {
            return Optional.empty();
        }
        if (!(instance.get() instanceof MindStatePort store)) {
            throw new IllegalStateException(
                    "心智状态端口的实现类型不符: " + resolution.implementationId()
                            + "（期望 " + MindStatePort.class.getSimpleName()
                            + "，实际 " + instance.get().getClass().getSimpleName() + "）");
        }
        MindStateRegistry target = registry.get();
        target.register(resolution.implementationId(), store);
        target.registerDeploymentDefault(store);
        return Optional.of(PortBindingResult.of(resolution, CAPABILITY_ID, BINDING_TARGET));
    }
}
