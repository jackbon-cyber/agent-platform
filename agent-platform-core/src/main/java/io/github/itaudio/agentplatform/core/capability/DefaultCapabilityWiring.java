package io.github.itaudio.agentplatform.core.capability;

import io.github.itaudio.agentplatform.core.capability.knowledge.KnowledgeProviderRegistry;
import io.github.itaudio.agentplatform.core.capability.knowledge.RagCapability;
import io.github.itaudio.agentplatform.core.capability.mcp.McpClientCapability;
import io.github.itaudio.agentplatform.core.capability.mcp.McpServerCapability;
import io.github.itaudio.agentplatform.core.capability.mcp.McpToolInvokerRegistry;
import io.github.itaudio.agentplatform.core.capability.memory.EpisodicMemoryCapability;
import io.github.itaudio.agentplatform.core.capability.memory.LongTermMemoryCapability;
import io.github.itaudio.agentplatform.core.capability.memory.LongTermStoreRegistry;
import io.github.itaudio.agentplatform.core.capability.memory.ShortTermMemoryCapability;
import io.github.itaudio.agentplatform.core.capability.memory.WorkingMemoryCapability;
import io.github.itaudio.agentplatform.core.capability.mindstate.MindStateCapability;
import io.github.itaudio.agentplatform.core.capability.mindstate.MindStateRegistry;
import io.github.itaudio.agentplatform.core.capability.mindstate.ProvenanceRegistry;
import io.github.itaudio.agentplatform.core.capability.message.MessageBusRegistry;
import io.github.itaudio.agentplatform.core.capability.multiagent.MultiAgentCapability;
import io.github.itaudio.agentplatform.core.capability.permission.PermissionCapability;
import io.github.itaudio.agentplatform.core.capability.port.CapabilitySideTargets;
import io.github.itaudio.agentplatform.core.capability.sandbox.SandboxBackendRegistry;
import io.github.itaudio.agentplatform.core.capability.sandbox.SandboxCapability;
import io.github.itaudio.agentplatform.core.capability.skill.SkillCapability;
import io.github.itaudio.agentplatform.core.capability.skill.SkillRepositoryRegistry;
import io.github.itaudio.agentplatform.core.capability.skill.SkillScannerRegistry;
import io.github.itaudio.agentplatform.core.capability.tracing.TracingCapability;
import io.github.itaudio.agentplatform.core.registry.DefaultCapabilityRegistry;
import io.github.itaudio.agentplatform.adapter.knowledge.local.LocalLexicalKnowledgeProvider;
import io.github.itaudio.agentplatform.adapter.mcp.DefaultMcpClientFactory;
import io.github.itaudio.agentplatform.adapter.mindstate.local.InMemoryMindStateAdapter;
import io.github.itaudio.agentplatform.adapter.sandbox.cli.CommandLineAvailabilityProbe;
import io.github.itaudio.agentplatform.adapter.sandbox.cli.CommandLineRunner;
import io.github.itaudio.agentplatform.adapter.sandbox.container.ContainerSandboxBackend;
import io.github.itaudio.agentplatform.adapter.sandbox.firecracker.FirecrackerSandboxBackend;
import io.github.itaudio.agentplatform.adapter.sandbox.kubernetes.KubernetesSandboxBackend;
import io.github.itaudio.agentplatform.adapter.skill.file.FileSkillRepository;
import io.github.itaudio.agentplatform.spi.capability.AgentCapability;
import io.github.itaudio.agentplatform.spi.governance.TenantResolver;
import io.github.itaudio.agentplatform.spi.knowledge.KnowledgeProvider;
import io.github.itaudio.agentplatform.spi.mcp.InMemoryMcpAuditSink;
import io.github.itaudio.agentplatform.spi.memory.InMemoryEpisodicStore;
import io.github.itaudio.agentplatform.spi.memory.InMemoryLongTermStore;
import io.github.itaudio.agentplatform.spi.memory.MemoryScope;
import io.github.itaudio.agentplatform.spi.memory.ScopeResolver;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxBackend;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxExecution;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxInstance;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxIsolationKey;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxPolicy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 默认能力装配 —— 平台<b>唯一</b>的默认能力注册实现。
 *
 * <p><b>为什么需要它</b>：
 * 能力实现类一直都在 {@code agent-platform-core} 里，
 * 但<b>没有任何一处</b>把它们注册进能力注册表 ——
 * {@code DefaultCapabilityRegistry.withAdapterBuilder()} 只决定
 * 「构建器从哪来」，<b>不注册任何能力</b>。
 * 于是「声明了能力」与「装得上能力」之间缺了一环：
 * 脚手架生成的工程声明了 8 项能力，装配期却报「能力未注册」。
 *
 * <p><b>注册 ≠ 启用</b>（关键）：
 * {@code agent-capability-model} 的「能力的加法式启用语义」约束的是
 * <b>装配期装配哪些能力</b>，<b>不是注册表里可以有哪些能力</b>。
 * 本类把已实现的能力<b>全部注册</b>，
 * 但 {@code DefaultCapabilityRegistry.assemble} 仍然只装配
 * 「定义显式声明过的那几项」——
 * 未声明的能力不产生任何副作用、上下文注入或资源开销。
 *
 * <p><b>为什么放在 core</b>：
 * server / starter / maven-plugin 三条生产装配路径<b>全都</b>依赖 core，
 * 且<b>都不依赖 starter</b>。放 core 才能被三者共用，
 * 杜绝「三处各写一份」导致的清单漂移。
 * 放 adapter 不行 —— adapter 不知道能力实现类（它们在 core），
 * 而 core 已依赖 adapter，形成循环依赖。
 *
 * <p><b>为什么不动 {@code DefaultCapabilityRegistry} 的构造语义</b>：
 * 「空注册表」是<b>可达且有用</b>的状态 ——
 * e2e 与守护测试要靠它验证「声明了未注册能力」的错误路径。
 * 因此本类采用<b>外部填充</b>而非构造注入：
 * 既复用既有的 {@code register} 契约，又不破坏任何既有构造路径。
 *
 * <p><b>沙箱后端由部署侧决定</b>：
 * 后端标识<b>不出现在</b>智能体定义与策略对象里（spec 硬约束）。
 * 本类在<b>装配期</b>按可用性探测自动选择 ——
 * 这属于<b>部署侧行为</b>，不构成「把后端硬编码进定义」。
 * 探测口径是「后端<b>真的能用</b>」（docker daemon 可达 / 集群可达），
 * 而不只是「可执行文件在 PATH 里」——
 * 后者会在 Docker Desktop 未启动时误判可用，让失败推迟到真实业务处理中。
 * 两个后端都不可用时，注入一个<b>总是报告不可用</b>的后端，
 * 由 {@link SandboxCapability#validate} 在装配期拒绝并给出可定位消息 ——
 * <b>复用既有的判定逻辑</b>，不引入第二套判定，也不静默回退。
 *
 * <p><b>零框架类型外泄</b>：本类只在 core 内部使用 adapter 的实现类，
 * 不对外暴露任何 adapter 类型。
 */
public final class DefaultCapabilityWiring {

    /** 默认的技能资源根目录 —— 与 {@code agent:package} 打包技能资源用的目录一致。 */
    public static final String DEFAULT_SKILLS_ROOT = "src/main/resources/skills";

    /** 默认的记忆归属主体标识。 */
    public static final String DEFAULT_MEMORY_OWNER_KEY = "default-agent";

    /** 默认的编排集群命名空间。 */
    public static final String DEFAULT_KUBERNETES_NAMESPACE = "agent-sandbox";

    /** 容器化后端的可执行文件名。 */
    private static final String DOCKER_EXECUTABLE = "docker";

    /** 编排集群后端的可执行文件名。 */
    private static final String KUBECTL_EXECUTABLE = "kubectl";

    /** Firecracker CLI 的可执行文件名。 */
    private static final String FIRECRACKER_EXECUTABLE = "firecrackerctl";

    /** 全部不可用时占位后端的标识。 */
    public static final String UNAVAILABLE_BACKEND_ID = "unavailable";

    /**
     * 默认能力标识集合 —— 本类<b>将会注册</b>的能力。
     *
     * <p>守护测试把它与 {@link ImplementedCapabilities} 的已实现集合对照，
     * 防止两份清单漂移。
     */
    public static final Set<String> DEFAULT_CAPABILITY_IDS = Set.of(
            ShortTermMemoryCapability.CAPABILITY_ID,
            WorkingMemoryCapability.CAPABILITY_ID,
            LongTermMemoryCapability.CAPABILITY_ID,
            EpisodicMemoryCapability.CAPABILITY_ID,
            MindStateCapability.CAPABILITY_ID,
            RagCapability.CAPABILITY_ID,
            SandboxCapability.CAPABILITY_ID,
            SkillCapability.CAPABILITY_ID,
            McpClientCapability.CAPABILITY_ID,
            McpServerCapability.CAPABILITY_ID,
            TracingCapability.CAPABILITY_ID,
            PermissionCapability.CAPABILITY_ID,
            MultiAgentCapability.CAPABILITY_ID);

    private DefaultCapabilityWiring() {
    }

    /**
     * 把默认能力注册进给定的注册表。
     *
     * @param registry 能力注册表；不可为 {@code null}
     * @throws IllegalArgumentException 注册表为 {@code null} 时抛出
     */
    public static void registerInto(DefaultCapabilityRegistry registry) {
        registerInto(registry, DefaultCapabilityWiringOptions.defaults());
    }

    /**
     * 把默认能力注册进给定的注册表 —— 以指定的部署选项装配。
     *
     * @param registry 能力注册表；不可为 {@code null}
     * @param options  部署选项；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public static void registerInto(
            DefaultCapabilityRegistry registry, DefaultCapabilityWiringOptions options) {
        registerInto(registry, options, new CapabilitySideTargets());
    }

    /**
     * 把默认能力注册进给定的注册表，并<b>登记能力侧落点</b>。
     *
     * <p><b>为什么需要登记落点</b>：
     * 端口绑定阶段要把「端口解析出的实现」接到「能力实际使用的注册表」，
     * 而这些注册表是本方法创建的 ——
     * 若不显式登记出来，绑定阶段就<b>够不着</b>它们，
     * 于是端口选中的实现与能力实际使用的实现永远是两个东西：
     * 配置改了不生效，且症状是「检索结果为空」这种远离病因的表现。
     *
     * @param registry 能力注册表；不可为 {@code null}
     * @param options  部署选项；不可为 {@code null}
     * @param targets  能力侧落点集合；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public static void registerInto(
            DefaultCapabilityRegistry registry,
            DefaultCapabilityWiringOptions options,
            CapabilitySideTargets targets) {
        if (registry == null) {
            throw new IllegalArgumentException("能力注册表不能为空");
        }
        if (options == null) {
            throw new IllegalArgumentException("默认能力装配选项不能为空");
        }
        if (targets == null) {
            throw new IllegalArgumentException("能力侧落点集合不能为空");
        }
        for (AgentCapability capability : buildCapabilities(options, targets).values()) {
            registry.register(capability);
        }
    }

    /**
     * 构造默认能力集合。
     *
     * @param options 部署选项
     * @param targets 能力侧落点集合 —— 创建出来的注册表登记在此，供端口绑定阶段接入
     * @return 能力标识 → 能力实现 的映射
     */
    private static Map<String, AgentCapability> buildCapabilities(
            DefaultCapabilityWiringOptions options, CapabilitySideTargets targets) {
        Map<String, AgentCapability> capabilities = new LinkedHashMap<>();

        // ① 短时记忆与工作记忆 —— 无外部依赖，直接构造。
        capabilities.put(
                ShortTermMemoryCapability.CAPABILITY_ID, new ShortTermMemoryCapability());
        capabilities.put(
                WorkingMemoryCapability.CAPABILITY_ID, new WorkingMemoryCapability());

        // ② 长期记忆与情景记忆 —— 作用域绑定到当前租户，
        //    否则记忆会落到一个与租户无关的固定作用域上 ——
        //    那等于记忆能力「装了但不工作」。
        ScopeResolver scopeResolver = new TenantBoundScopeResolver(options);
        // 长期记忆存储注册表 —— 端口绑定阶段要把
        // {@code memory.semantic} 端口选中的实现接进来，
        // 因此必须登记为能力侧落点。
        LongTermStoreRegistry longTermStoreRegistry = new LongTermStoreRegistry();
        targets.register(longTermStoreRegistry);
        capabilities.put(
                LongTermMemoryCapability.CAPABILITY_ID,
                new LongTermMemoryCapability(
                        longTermStoreRegistry, new InMemoryLongTermStore(scopeResolver), Clock.systemUTC()));
        capabilities.put(
                EpisodicMemoryCapability.CAPABILITY_ID,
                new EpisodicMemoryCapability(new InMemoryEpisodicStore(scopeResolver)));

        // ② 之二 心智状态 —— 与情景记忆并存但语义不同：
        //     情景记忆存「发生过的事」，心智状态存「推断出的判断」。
        //     心智状态存储注册表 —— 端口绑定阶段要把
        //     {@code memory.mindstate} 端口选中的实现接进来，
        //     因此必须登记为能力侧落点。
        MindStateRegistry mindStateRegistry = new MindStateRegistry();
        targets.register(MindStateRegistry.class, mindStateRegistry);
        capabilities.put(
                MindStateCapability.CAPABILITY_ID,
                new MindStateCapability(
                        mindStateRegistry, new InMemoryMindStateAdapter(scopeResolver)));
        // 溯源注册表 —— 与心智状态分开成两个落点：
        //     溯源写入失败不应让心智状态的读写一起不可用。
        ProvenanceRegistry provenanceRegistry = new ProvenanceRegistry();
        targets.register(ProvenanceRegistry.class, provenanceRegistry);

        // ③ 通用知识检索 —— 本地词形匹配后端（真分词、真检索，无外部依赖）。
        //    注册表项与默认后端<b>必须是同一个实例</b>：
        //    若是两个实例，装配期按 provider 解析到的会是注册表里的那个（空的），
        //    而配置指向 default 时用的是构造注入的那个 —— 两份状态会分叉。
        KnowledgeProvider knowledgeProvider = new LocalLexicalKnowledgeProvider();
        // 知识检索后端注册表 —— 端口绑定阶段要把
        // {@code knowledge.retriever} 端口选中的实现接进来。
        KnowledgeProviderRegistry knowledgeProviderRegistry =
                new KnowledgeProviderRegistry().register(knowledgeProvider);
        targets.register(knowledgeProviderRegistry);
        capabilities.put(
                RagCapability.CAPABILITY_ID,
                new RagCapability(knowledgeProviderRegistry, knowledgeProvider));

        // ④ 沙箱 —— 后端由部署侧探测选择；都不可用时注入占位后端，
        //    由能力自身在装配期拒绝。
        SandboxBackendSelection sandbox = options.sandboxBackendSelector().select();
        // 沙箱后端注册表 —— 端口绑定阶段要把沙箱后端接进来。
        SandboxBackendRegistry sandboxBackendRegistry = new SandboxBackendRegistry();
        targets.register(sandboxBackendRegistry);
        capabilities.put(
                SandboxCapability.CAPABILITY_ID, new SandboxCapability(sandbox.backend()));

        // ⑤ 技能 —— 来源指向工程的技能目录。
        //    目录不存在时<b>不注册任何来源</b>：
        //    可用技能集为空是合法状态，装配失败才是缺陷。
        SkillRepositoryRegistry skillRegistry = new SkillRepositoryRegistry();
        targets.register(skillRegistry);
        Path skillsRoot = Path.of(options.skillsRoot());
        if (Files.isDirectory(skillsRoot)) {
            skillRegistry.register(new FileSkillRepository(skillsRoot));
        }
        // 技能安全扫描器注册表 —— 端口绑定阶段要把
        // {@code security.threat} 端口选中的实现桥接后接进来。
        SkillScannerRegistry skillScannerRegistry = new SkillScannerRegistry();
        targets.register(skillScannerRegistry);
        capabilities.put(
                SkillCapability.CAPABILITY_ID,
                new SkillCapability(
                        skillRegistry, null, skillScannerRegistry, Clock.systemUTC()));

        // ⑥ MCP 客户端 —— 默认工厂 + 进程内审计出口。
        //    MCP 工具调用器注册表 —— 端口绑定阶段要把
        //    {@code orchestration.mcp} 端口选中的实现接进来。
        McpToolInvokerRegistry mcpInvokerRegistry = new McpToolInvokerRegistry();
        targets.register(mcpInvokerRegistry);
        capabilities.put(
                McpClientCapability.CAPABILITY_ID,
                new McpClientCapability(
                        new DefaultMcpClientFactory(), new InMemoryMcpAuditSink(), mcpInvokerRegistry));
        // ⑦ MCP 服务端 —— 本期只做声明识别与工具参数校验，无外部依赖。
        capabilities.put(
                McpServerCapability.CAPABILITY_ID, new McpServerCapability());

        // ⑧ 部署级默认消息总线注册表 —— 端口绑定阶段要把
        //    {@code message.bus} 端口选中的实现接进来。
        //    消息总线是<b>部署级</b>设施，不归属某个具体能力 ——
        //    因此这里只登记落点，不创建能力。
        targets.register(new MessageBusRegistry());

        // ⑧ 链路追踪与权限管控 —— 无外部依赖。
        capabilities.put(TracingCapability.CAPABILITY_ID, new TracingCapability());
        capabilities.put(PermissionCapability.CAPABILITY_ID, new PermissionCapability());

        // ⑨ 多智能体编排 —— 无外部依赖；未注入留痕出口时能力仍可用。
        capabilities.put(MultiAgentCapability.CAPABILITY_ID, new MultiAgentCapability());

        return capabilities;
    }

    /**
     * 按可用性探测选择沙箱后端。
     *
     * <p><b>探测口径是「后端真的能用」而不是「可执行文件在 PATH 里」</b>：
     * {@code docker.exe} 存在但 daemon 没起（Windows 上 Docker Desktop 未启动
     * 就是这种形态）是真实存在的部署状态 ——
     * 只查文件存在性会让装配期<b>误判后端可用</b>，
     * 直到真实业务要建沙箱时才失败，那时已经在处理请求了。
     * 因此探测执行一条<b>只读零副作用</b>的命令：
     * docker 问 {@code docker version}（daemon 版本），
     * kubectl 问 {@code kubectl version}（集群版本）。
     *
     * <p><b>探测有超时</b>：CLI 卡住（daemon 半死、集群网络黑洞）不能让装配一直等。
     * 超时后进程被强制销毁，不留孤儿进程。
     *
     * <p><b>两个后端都不可用时</b>返回占位后端，
     * 由 {@link SandboxCapability#validate} 在装配期拒绝 —
     * <b>复用既有的判定逻辑</b>，不引入第二套判定，也不静默回退。
     *
     * @return 后端选择结果；两者都不可用时返回占位后端
     */
    public static SandboxBackendSelection selectSandboxBackend() {
        return selectSandboxBackend(DefaultCapabilityWiring::probeDefaultSandboxBackend);
    }

    /**
     * 按给定的选择器选取沙箱后端。
     *
     * @param selector 后端选择器；不可为 {@code null}
     * @return 后端选择结果
     * @throws IllegalArgumentException 选择器为 {@code null} 时抛出
     */
    public static SandboxBackendSelection selectSandboxBackend(
            SandboxBackendSelector selector) {
        if (selector == null) {
            throw new IllegalArgumentException("沙箱后端选择器不能为空");
        }
        SandboxBackendSelection selection = selector.select();
        if (selection == null) {
            throw new IllegalStateException(
                    "沙箱后端选择器未返回选择结果（装配失败，不做静默回退）");
        }
        return selection;
    }

    /**
     * 默认探测 —— microVM 优先，其次容器，最后编排集群。
     *
     * <p>探测的是<b>后端真的可用</b>（daemon 可达 / 集群可达 / 虚拟化可用），
     * 不是「可执行文件在 PATH 里」。
     * microVM 排在首位，因为常驻 Agent 的云端电脑以强隔离与快照休眠为首选；
     * 开发与无虚拟化环境仍可自动落到容器 / 编排集群后端。
     *
     * @return 后端选择结果
     */
    private static SandboxBackendSelection probeDefaultSandboxBackend() {
        CommandLineRunner runner = new CommandLineRunner();
        CommandLineAvailabilityProbe probe = new CommandLineAvailabilityProbe(runner);

        // 先看可执行文件在不在 —— 不在就连探测都不必做，省掉一次进程创建。
        boolean firecrackerExecutablePresent = isExecutableAvailable(FIRECRACKER_EXECUTABLE);
        boolean dockerExecutablePresent = isExecutableAvailable(DOCKER_EXECUTABLE);
        boolean kubectlExecutablePresent = isExecutableAvailable(KUBECTL_EXECUTABLE);

        boolean firecrackerUsable = firecrackerExecutablePresent
                && new FirecrackerSandboxBackend.CommandLineAvailabilityProbe(
                        runner, FIRECRACKER_EXECUTABLE).available();
        // docker 在 PATH 里但 daemon 没起 —— 这是「不可用」，
        // 但不能因此就跳过 kubectl：编排集群后端可能恰恰是这台机器上唯一能用的。
        boolean dockerUsable = dockerExecutablePresent
                && probe.isDockerDaemonReachable(DOCKER_EXECUTABLE);
        boolean kubectlUsable = kubectlExecutablePresent
                && probe.isKubernetesClusterReachable(KUBECTL_EXECUTABLE);

        if (firecrackerUsable) {
            FirecrackerSandboxBackend backend = new FirecrackerSandboxBackend(
                    runner, FIRECRACKER_EXECUTABLE,
                    Path.of(System.getProperty("java.io.tmpdir")), () -> true);
            return new SandboxBackendSelection(
                    FirecrackerSandboxBackend.BACKEND_ID, backend, "");
        }
        if (dockerUsable) {
            ContainerSandboxBackend backend = new ContainerSandboxBackend(
                    runner, DOCKER_EXECUTABLE, () -> true);
            return new SandboxBackendSelection(
                    ContainerSandboxBackend.BACKEND_ID, backend, "");
        }
        if (kubectlUsable) {
            KubernetesSandboxBackend backend = new KubernetesSandboxBackend(
                    runner,
                    KUBECTL_EXECUTABLE,
                    DEFAULT_KUBERNETES_NAMESPACE,
                    () -> true,
                    executable -> true);
            return new SandboxBackendSelection(
                    KubernetesSandboxBackend.BACKEND_ID, backend, "");
        }
        // 三者都不可用 —— 返回占位后端，由 SandboxCapability 在装配期拒绝。
        String reason = describeUnavailableBackends(
                firecrackerExecutablePresent, dockerExecutablePresent, kubectlExecutablePresent);
        return new SandboxBackendSelection(
                UNAVAILABLE_BACKEND_ID, new UnavailableSandboxBackend(reason), reason);
    }

    /**
     * 描述沙箱后端不可用的原因。
     *
     * <p><b>为什么区分「可执行文件缺失」与「服务不可达」</b>：
     * 前者的处置是「安装 CLI」，后者的处置是「启动 daemon / 连集群」。
     * 混在一句里，运维只能自己猜该做哪件事。
     *
     * @param firecrackerExecutablePresent Firecracker CLI 是否存在
     * @param dockerExecutablePresent docker 可执行文件是否存在
     * @param kubectlExecutablePresent kubectl 可执行文件是否存在
     * @return 可用性诊断文本
     */
    private static String describeUnavailableBackends(
            boolean firecrackerExecutablePresent,
            boolean dockerExecutablePresent,
            boolean kubectlExecutablePresent) {
        StringBuilder reason = new StringBuilder();
        reason.append("沙箱后端在当前环境均不可用：");
        if (firecrackerExecutablePresent) {
            reason.append("microVM 后端的 ")
                    .append(FIRECRACKER_EXECUTABLE)
                    .append(" 可执行文件存在，但虚拟化环境不可用");
        } else {
            reason.append("microVM 后端需要 ").append(FIRECRACKER_EXECUTABLE)
                    .append(" 可执行文件（未在 PATH 中找到）");
        }
        reason.append("；");
        if (dockerExecutablePresent) {
            reason.append("容器化后端的 ")
                    .append(DOCKER_EXECUTABLE)
                    .append(" 可执行文件存在，但 docker daemon 不可达")
                    .append("（请启动 Docker 服务）");
        } else {
            reason.append("容器化后端需要 ").append(DOCKER_EXECUTABLE)
                    .append(" 可执行文件（未在 PATH 中找到）");
        }
        reason.append("；");
        if (kubectlExecutablePresent) {
            reason.append("编排集群后端的 ")
                    .append(KUBECTL_EXECUTABLE)
                    .append(" 可执行文件存在，但集群不可达")
                    .append("（请检查 kubeconfig 与集群连通性）");
        } else {
            reason.append("编排集群后端需要 ").append(KUBECTL_EXECUTABLE)
                    .append(" 可执行文件（未在 PATH 中找到）");
        }
        reason.append("；装配失败，不做静默回退");
        return reason.toString();
    }

    /**
     * 判断指定可执行文件在当前环境是否存在。
     *
     * <p><b>只查存在性，不执行它</b> —— 探测必须无副作用、无启动开销。
     *
     * @param executableName 可执行文件名；不可为空白
     * @return 存在且可执行时返回 {@code true}
     */
    private static boolean isExecutableAvailable(String executableName) {
        if (executableName == null || executableName.isBlank()) {
            return false;
        }
        String path = System.getenv("PATH");
        if (path == null || path.isBlank()) {
            return false;
        }
        for (String directory : path.split(java.io.File.pathSeparator)) {
            if (directory.isBlank()) {
                continue;
            }
            Path candidate = Path.of(directory, executableName);
            if (Files.isRegularFile(candidate) && Files.isExecutable(candidate)) {
                return true;
            }
            // Windows 上可执行文件通常带 .exe 后缀。
            Path windowsCandidate = Path.of(directory, executableName + ".exe");
            if (Files.isRegularFile(windowsCandidate) && Files.isExecutable(windowsCandidate)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 沙箱后端选择结果。
     *
     * @param backendId         选中的后端标识；不可为空白
     * @param backend           后端实现；不可为 {@code null}
     * @param unavailableReason 不可用的原因；可用时为空串
     */
    public record SandboxBackendSelection(
            String backendId, SandboxBackend backend, String unavailableReason) {

        /**
         * 规范化构造：校验必填字段。
         *
         * @throws IllegalArgumentException 参数非法时抛出
         */
        public SandboxBackendSelection {
            if (backendId == null || backendId.isBlank()) {
                throw new IllegalArgumentException("沙箱后端标识不能为空");
            }
            if (backend == null) {
                throw new IllegalArgumentException("沙箱后端不能为空");
            }
            backendId = backendId.trim();
            unavailableReason = unavailableReason == null ? "" : unavailableReason;
        }

        /**
         * 判断选中的后端是否可用。
         *
         * @return 后端报告可用时返回 {@code true}
         */
        public boolean available() {
            return backend.available();
        }
    }

    /**
     * 沙箱后端选择器 —— 部署侧决定用哪个后端的扩展点。
     */
    @FunctionalInterface
    public interface SandboxBackendSelector {

        /**
         * 选择一个沙箱后端。
         *
         * @return 后端选择结果；不可为 {@code null}
         */
        SandboxBackendSelection select();
    }

    /**
     * 租户绑定的作用域解析器 —— 记忆读写的作用域由当前租户决定。
     *
     * <p><b>为什么每次读写都重新解析</b>：
     * {@code ScopeResolver} 的契约形状是「只暴露 {@code currentScope()}，
     * 不给『指定作用域』的入口」—— 目的是把作用域收进实现，
     * 由实现自己解析并强制附加到查询条件，杜绝越权读取。
     * 若在构造时把租户固化，租户切换后记忆读写仍落在旧租户上。
     */
    private static final class TenantBoundScopeResolver implements ScopeResolver {

        /** 部署选项。 */
        private final DefaultCapabilityWiringOptions options;

        /**
         * 构造作用域解析器。
         *
         * @param options 部署选项
         */
        TenantBoundScopeResolver(DefaultCapabilityWiringOptions options) {
            this.options = options;
        }

        @Override
        public MemoryScope currentScope() {
            return new MemoryScope(
                    options.tenantResolver().currentTenant(), options.memoryOwnerKey());
        }
    }

    /**
     * 占位沙箱后端 —— 两个后端都不可用时使用。
     *
     * <p><b>它必须「存在」而不是「抛异常」</b>：
     * {@code SandboxCapability} 的构造器要求后端非空，
     * 而「后端不可用 → 装配期失败」这条判定写在能力的
     * {@code validate} 里 —— 只有装配了该能力才会走到那里。
     * 因此未声明沙箱能力的定义<b>完全不受影响</b>
     * （符合「未声明的能力不产生任何副作用」）。
     */
    private static final class UnavailableSandboxBackend implements SandboxBackend {

        /** 不可用原因。 */
        private final String reason;

        /**
         * 构造占位后端。
         *
         * @param reason 不可用原因；不可为空白
         */
        UnavailableSandboxBackend(String reason) {
            this.reason = reason;
        }

        @Override
        public String id() {
            return UNAVAILABLE_BACKEND_ID;
        }

        @Override
        public boolean available() {
            return false;
        }

        @Override
        public SandboxInstance create(
                SandboxIsolationKey key, String image, SandboxPolicy policy) {
            throw failure();
        }

        @Override
        public SandboxExecution execute(SandboxIsolationKey key, String command) {
            throw failure();
        }

        @Override
        public void destroy(SandboxIsolationKey key) {
            throw failure();
        }

        @Override
        public List<String> listFiles(SandboxIsolationKey key) {
            throw failure();
        }

        @Override
        public byte[] readFile(SandboxIsolationKey key, String filePath) {
            throw failure();
        }

        @Override
        public void deliverArtifact(SandboxIsolationKey key, String filePath, String target) {
            throw failure();
        }

        /**
         * 构造不可用异常。
         *
         * @return 契约异常
         */
        private SandboxBackendException failure() {
            return new SandboxBackendException(reason);
        }
    }
}
