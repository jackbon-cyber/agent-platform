package io.github.itaudio.agentplatform.core.capability.port;

import io.github.itaudio.agentplatform.core.capability.message.MessageBusRegistry;
import io.github.itaudio.agentplatform.spi.message.MessageBusPort;
import io.github.itaudio.agentplatform.spi.port.PortResolution;
import io.github.itaudio.agentplatform.spec.PortImplementationIds;
import java.util.Optional;
import java.util.Set;

/**
 * 消息总线端口的绑定器 —— 把 {@code message.bus} 端口接到
 * 平台侧的<b>部署级默认消息总线</b>。
 *
 * <p><b>直接绑定的原因</b>：
 * {@link MessageBusPort} 就是平台内部异步路径要用的契约，
 * 不需要像检索端口那样做契约桥接 ——
 * 实现实例登记进 {@link MessageBusRegistry} 即可。
 *
 * <p><b>为什么这个绑定在装配期就有意义</b>：
 * 端口解析出来的实现<b>可能不在智能体的能力声明里</b> ——
 * 消息总线是<b>部署级</b>设施，不是某个智能体的能力。
 * 若绑定挂在能力装配上，没声明消息能力的智能体就用不上部署选中的总线。
 * 因此绑定落在<b>装配期</b>（每次装配都执行），
 * 而不是挂在某个具体能力的 apply 上。
 *
 * <p><b>降级事实必须一并传递</b>：
 * 端口解析器选中了降级实现时，
 * 降级标记与原因一并登记进注册表 ——
 * 这样「线上跑的是内存态总线」这件事在运行期可查，
 * 而不是靠看实现类名猜。
 *
 * <p><b>零技术栈</b>：本类只用 JDK 类型与平台自身的契约。
 */
public final class MessageBusPortBinder implements CapabilityPortBinder {

    /** 能力侧落点描述 —— 用于绑定结果记录。 */
    public static final String BINDING_TARGET = "部署级默认消息总线注册表";

    /** 能力标识 —— 消息总线是部署级设施，不归属某个具体能力。 */
    public static final String CAPABILITY_ID = "message.bus";

    @Override
    public String portId() {
        return MessageBusPort.PORT_ID;
    }

    @Override
    public Set<String> supportedConfigValues() {
        return PortImplementationIds.ofPort(MessageBusPort.PORT_ID);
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
        Optional<MessageBusRegistry> registry = context.registry(MessageBusRegistry.class);
        if (registry.isEmpty()) {
            // 没有注册表就没有落点 —— 不报错，但也确实没接上。
            return Optional.empty();
        }
        Optional<Object> instance = context.supplyInstance(resolution.implementationId());
        if (instance.isEmpty()) {
            return Optional.empty();
        }
        if (!(instance.get() instanceof MessageBusPort bus)) {
            throw new IllegalStateException(
                    "消息总线端口的实现类型不符: " + resolution.implementationId()
                            + "（期望 " + MessageBusPort.class.getSimpleName()
                            + "，实际 " + instance.get().getClass().getSimpleName() + "）");
        }
        MessageBusRegistry target = registry.get();
        target.registerDeploymentDefault(
                bus, resolution.degraded(), resolution.degradationReason());
        return Optional.of(PortBindingResult.of(resolution, CAPABILITY_ID, BINDING_TARGET));
    }
}
