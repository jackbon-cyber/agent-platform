package io.github.itaudio.agentplatform.core.capability.port;

import io.github.itaudio.agentplatform.core.capability.loop.LoopTaskTableRegistry;
import io.github.itaudio.agentplatform.spi.loop.LoopTaskTablePort;
import io.github.itaudio.agentplatform.spi.port.PortResolution;
import io.github.itaudio.agentplatform.spec.PortImplementationIds;
import java.util.Optional;
import java.util.Set;

/**
 * 闭环任务表端口的绑定器 —— 把 {@code loop.task.table} 端口接到
 * 平台侧的<b>部署级默认任务表</b>。
 *
 * <p><b>直接绑定的原因</b>：
 * {@link LoopTaskTablePort} 就是闭环编排要用的契约，
 * 不需要做契约桥接 —— 实现实例登记进 {@link LoopTaskTableRegistry} 即可。
 *
 * <p><b>为什么这个绑定在装配期就有意义</b>：
 * 任务表是<b>部署级</b>设施，不是某个智能体的能力 ——
 * 四条 Loop 是四个智能体，但共享同一张任务表。
 * 若绑定挂在能力装配上，没声明闭环能力的智能体就用不上部署选中的任务表，
 * 而「四条 Loop 共享一张表」这件事就落空了。
 *
 * <p><b>降级事实必须一并传递</b>：
 * 端口解析器选中了降级实现时，
 * 降级标记与原因一并登记进注册表 ——
 * 这样「线上跑的是内存态任务表」这件事在运行期可查。
 * 对闭环而言这条尤其重要：状态存在内存里意味着进程退出即丢。
 *
 * <p><b>零技术栈</b>：本类只用 JDK 类型与平台自身的契约。
 */
public final class LoopTaskTablePortBinder implements CapabilityPortBinder {

    /** 能力侧落点描述 —— 用于绑定结果记录。 */
    public static final String BINDING_TARGET = "部署级默认闭环任务表注册表";

    /** 能力标识 —— 任务表是部署级设施，不归属某个具体能力。 */
    public static final String CAPABILITY_ID = "loop.task.table";

    @Override
    public String portId() {
        return LoopTaskTablePort.PORT_ID;
    }

    @Override
    public Set<String> supportedConfigValues() {
        return PortImplementationIds.ofPort(LoopTaskTablePort.PORT_ID);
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
        Optional<LoopTaskTableRegistry> registry = context.registry(LoopTaskTableRegistry.class);
        if (registry.isEmpty()) {
            // 没有注册表就没有落点 —— 不报错，但也确实没接上。
            return Optional.empty();
        }
        Optional<Object> instance = context.supplyInstance(resolution.implementationId());
        if (instance.isEmpty()) {
            return Optional.empty();
        }
        if (!(instance.get() instanceof LoopTaskTablePort table)) {
            throw new IllegalStateException(
                    "闭环任务表端口的实现类型不符: " + resolution.implementationId()
                            + "（期望 " + LoopTaskTablePort.class.getSimpleName()
                            + "，实际 " + instance.get().getClass().getSimpleName() + "）");
        }
        LoopTaskTableRegistry target = registry.get();
        target.register(resolution.implementationId(), table);
        target.registerDeploymentDefault(
                resolution.implementationId(), table,
                resolution.degraded(), resolution.degradationReason());
        return Optional.of(PortBindingResult.of(resolution, CAPABILITY_ID, BINDING_TARGET));
    }
}
