package io.github.itaudio.agentplatform.loop;

import io.github.itaudio.agentplatform.core.capability.loop.LoopGitPlatformRegistry;
import io.github.itaudio.agentplatform.core.capability.loop.LoopTaskTableRegistry;
import io.github.itaudio.agentplatform.core.capability.port.CapabilityPortBinderRegistry;
import io.github.itaudio.agentplatform.core.capability.port.DefaultPortBindingContext;
import io.github.itaudio.agentplatform.core.port.PortResolver;
import io.github.itaudio.agentplatform.spi.port.PortRegistry;
import io.github.itaudio.agentplatform.spi.port.PortResolution;
import io.github.itaudio.agentplatform.spec.port.PortSelection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 闭环端口的<b>部署级</b>绑定器 —— 把部署配置选中的两条闭环端口接到闭环落点。
 *
 * <p><b>为什么闭环要在部署期绑定，而不在智能体装配期</b>：
 * 闭环的两条端口（任务表、Git 平台）是<b>部署级</b>设施 ——
 * 四条 Loop 是四个智能体，但共享<b>同一张</b>任务表。
 * 若按智能体装配，每个智能体都会得到自己的一份任务表，
 * 于是「交接」根本不存在，闭环退化成四条互不相干的流水线。
 *
 * <p><b>为什么不能只靠智能体装配期绑定</b>：
 * 智能体装配期绑定有个隐含前提 —— <b>装配过智能体</b>。
 * 而闭环的可达性检查（{@code /api/v1/loop/wiring}）
 * 与闭环接口本身必须在<b>没有装配任何智能体</b>时也能工作。
 * 否则「闭环是否接线」这个问题在启动后、装配前这段时间里<b>无法回答</b> ——
 * 而那恰恰是运维最先要问的问题。
 *
 * <p><b>为什么只解析这两条端口</b>：
 * 其余端口（知识检索、长期记忆、沙箱等）服务于<b>某个能力</b>，
 * 由智能体装配期按需绑定；
 * 部署期把它们也解析一遍，会让「某个与闭环无关的端口不可用」
 * 变成闭环启动的阻塞项 —— 那是不该有的耦合。
 *
 * <p><b>为什么复用同一个解析器</b>：
 * 部署期绑定与装配期绑定若各写一套，解析优先级就会漂移 ——
 * 「装配期选了 JDBC、部署期选了内存态」这类不一致极难定位。
 * 复用 {@link PortResolver} 保证两条路径口径一致。
 *
 * <p><b>零技术栈</b>：本类只用 JDK 类型与平台自身的契约。
 */
public final class LoopDeploymentPortBinder {

    /** 闭环任务表端口标识。 */
    public static final String TASK_TABLE_PORT_ID = "loop.task.table";

    /** Git 平台端口标识。 */
    public static final String GIT_PLATFORM_PORT_ID = "loop.git.platform";

    /** 端口注册表。 */
    private final PortRegistry portRegistry;

    /** 部署侧的显式配置 —— 端口标识 → 实现标识。 */
    private final Map<String, String> explicitConfig;

    /** 闭环任务表注册表 —— 绑定落点。 */
    private final LoopTaskTableRegistry taskTableRegistry;

    /** Git 平台注册表 —— 绑定落点。 */
    private final LoopGitPlatformRegistry gitPlatformRegistry;

    /**
     * 以端口注册表与两个落点构造绑定器。
     *
     * @param portRegistry        端口注册表；不可为 {@code null}
     * @param explicitConfig      部署侧显式配置；不可为 {@code null}
     * @param taskTableRegistry   闭环任务表注册表；不可为 {@code null}
     * @param gitPlatformRegistry Git 平台注册表；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public LoopDeploymentPortBinder(
            PortRegistry portRegistry,
            Map<String, String> explicitConfig,
            LoopTaskTableRegistry taskTableRegistry,
            LoopGitPlatformRegistry gitPlatformRegistry) {
        if (portRegistry == null) {
            throw new IllegalArgumentException("端口注册表不能为空");
        }
        if (explicitConfig == null) {
            throw new IllegalArgumentException("部署侧显式配置不能为空");
        }
        if (taskTableRegistry == null) {
            throw new IllegalArgumentException("闭环任务表注册表不能为空");
        }
        if (gitPlatformRegistry == null) {
            throw new IllegalArgumentException("Git 平台注册表不能为空");
        }
        this.portRegistry = portRegistry;
        this.explicitConfig = Map.copyOf(explicitConfig);
        this.taskTableRegistry = taskTableRegistry;
        this.gitPlatformRegistry = gitPlatformRegistry;
    }

    /**
     * 执行部署级绑定 —— 把两条闭环端口接到闭环落点。
     *
     * @return 本次绑定的解析结果（按任务表、Git 平台的顺序）
     * @throws io.github.itaudio.agentplatform.spi.port.PortResolutionException
     *         端口选不出可用实现时抛出
     */
    public List<PortResolution> bind() {
        PortResolver resolver = new PortResolver(portRegistry);
        DefaultPortBindingContext context = new DefaultPortBindingContext(portRegistry);
        context.registerRegistry(LoopTaskTableRegistry.class, taskTableRegistry);
        context.registerRegistry(LoopGitPlatformRegistry.class, gitPlatformRegistry);

        CapabilityPortBinderRegistry binders = CapabilityPortBinderRegistry.createDefault();
        Map<String, PortResolution> resolutions = new LinkedHashMap<>();
        for (String portId : List.of(TASK_TABLE_PORT_ID, GIT_PLATFORM_PORT_ID)) {
            PortResolution resolution = resolver.resolve(
                    portId, List.<PortSelection>of(), explicitConfig);
            resolutions.put(portId, resolution);
            binders.binderOf(portId)
                    .flatMap(binder -> binder.bind(resolution, context));
        }
        return List.copyOf(resolutions.values());
    }
}
