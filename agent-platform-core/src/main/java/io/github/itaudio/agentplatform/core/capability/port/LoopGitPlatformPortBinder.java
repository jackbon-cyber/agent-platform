package io.github.itaudio.agentplatform.core.capability.port;

import io.github.itaudio.agentplatform.core.capability.loop.LoopGitPlatformRegistry;
import io.github.itaudio.agentplatform.spi.loop.GitPlatformPort;
import io.github.itaudio.agentplatform.spi.port.PortResolution;
import io.github.itaudio.agentplatform.spec.PortImplementationIds;
import java.util.Optional;
import java.util.Set;

/**
 * Git 平台端口的绑定器 —— 把 {@code loop.git.platform} 端口接到
 * 平台侧的<b>部署级默认 Git 平台</b>。
 *
 * <p><b>直接绑定的原因</b>：
 * {@link GitPlatformPort} 就是修复线与发现线要用的契约，
 * 不需要做契约桥接 —— 实现实例登记进 {@link LoopGitPlatformRegistry} 即可。
 *
 * <p><b>为什么这个绑定在装配期就有意义</b>：
 * Git 平台是<b>部署级</b>设施 —— 提单与提 MR 的落点由部署决定，
 * 不由某个智能体的能力声明决定。
 *
 * <p><b>降级事实必须一并传递</b>：
 * Git 平台的降级实现只把动作记到本地、<b>不真正执行</b> ——
 * 「提单返回了标识但其实什么都没发生」是最需要被看见的一类降级。
 * 因此降级标记与原因一并登记进注册表。
 *
 * <p><b>零技术栈</b>：本类只用 JDK 类型与平台自身的契约。
 */
public final class LoopGitPlatformPortBinder implements CapabilityPortBinder {

    /** 能力侧落点描述 —— 用于绑定结果记录。 */
    public static final String BINDING_TARGET = "部署级默认 Git 平台注册表";

    /** 能力标识 —— Git 平台是部署级设施，不归属某个具体能力。 */
    public static final String CAPABILITY_ID = "loop.git.platform";

    @Override
    public String portId() {
        return GitPlatformPort.PORT_ID;
    }

    @Override
    public Set<String> supportedConfigValues() {
        return PortImplementationIds.ofPort(GitPlatformPort.PORT_ID);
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
        Optional<LoopGitPlatformRegistry> registry = context.registry(LoopGitPlatformRegistry.class);
        if (registry.isEmpty()) {
            // 没有注册表就没有落点 —— 不报错，但也确实没接上。
            return Optional.empty();
        }
        Optional<Object> instance = context.supplyInstance(resolution.implementationId());
        if (instance.isEmpty()) {
            return Optional.empty();
        }
        if (!(instance.get() instanceof GitPlatformPort platform)) {
            throw new IllegalStateException(
                    "Git 平台端口的实现类型不符: " + resolution.implementationId()
                            + "（期望 " + GitPlatformPort.class.getSimpleName()
                            + "，实际 " + instance.get().getClass().getSimpleName() + "）");
        }
        LoopGitPlatformRegistry target = registry.get();
        target.register(resolution.implementationId(), platform);
        target.registerDeploymentDefault(
                resolution.implementationId(), platform,
                resolution.degraded(), resolution.degradationReason());
        return Optional.of(PortBindingResult.of(resolution, CAPABILITY_ID, BINDING_TARGET));
    }
}
