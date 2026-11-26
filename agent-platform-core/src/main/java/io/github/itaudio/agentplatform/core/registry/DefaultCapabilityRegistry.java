package io.github.itaudio.agentplatform.core.registry;

import io.github.itaudio.agentplatform.adapter.HarnessAgentBuilder;
import io.github.itaudio.agentplatform.core.AssemblyFragments;
import io.github.itaudio.agentplatform.core.port.PortAssemblyResolver;
import io.github.itaudio.agentplatform.core.port.DefaultPortRegistry;
import io.github.itaudio.agentplatform.core.port.PortContractGate;
import io.github.itaudio.agentplatform.spi.capability.AgentBuilder;
import io.github.itaudio.agentplatform.spi.capability.AgentCapability;
import io.github.itaudio.agentplatform.spi.capability.CapabilityAssembly;
import io.github.itaudio.agentplatform.spi.capability.CapabilityContext;
import io.github.itaudio.agentplatform.spi.capability.CapabilityRegistry;
import io.github.itaudio.agentplatform.spi.port.PortRegistry;
import io.github.itaudio.agentplatform.spi.port.PortResolution;
import io.github.itaudio.agentplatform.spi.prompt.PromptFragment;
import io.github.itaudio.agentplatform.spi.prompt.PromptPriority;
import io.github.itaudio.agentplatform.spec.AgentSpec;
import io.github.itaudio.agentplatform.spec.CapabilityConfigSchema;
import io.github.itaudio.agentplatform.spec.CapabilitySpec;
import io.github.itaudio.agentplatform.spec.IntegrationSpec;
import io.github.itaudio.agentplatform.spec.Metadata;
import io.github.itaudio.agentplatform.spec.ModelSpec;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/**
 * 默认能力注册表 —— 装配期完成能力集合的校验、排序与装配。
 *
 * <p><b>装配期的检测义务</b>：依赖缺失、互斥冲突、未注册能力
 * 全部在装配期（而非运行期）暴露，装配失败 SHALL NOT 产生可运行的智能体实例。
 *
 * <p><b>装配失败不留半装配状态</b>：装配过程中任一能力的校验或装配失败时，
 * 本类会<b>回滚</b> —— 对全部已注册能力再调一次
 * {@link AgentCapability#onAssemblyStart()}，
 * 使全部能力一致回到「未装配」态后重新抛出原异常。
 * 否则失败前已装配成功的能力会保留可用的读写入口，
 * 出现「装配失败却没有智能体实例，记忆层却仍然可用」的状态。
 *
 * <p><b>装配域由本类独占</b>：每次 {@link #assemble(AgentSpec, CapabilityContext)}
 * 调用都创建<b>全新</b>的构建器与<b>全新</b>的 {@link AssemblyFragments}，
 * 并由本类自行把定义的基础系统提示词贡献为 {@code BASE} 片段。
 * 因此无论调用方经由本类还是经由 {@code AgentAssembler} 进入装配，
 * 得到的片段集合与合成结果都完全一致 ——
 * 不存在"同一个契约方法有两条语义不同的路径"。
 *
 * <p><b>能力标识受契约表约束</b>：{@link CapabilityConfigSchema#CAPABILITY_IDS}
 * 是能力标识的唯一权威表，注册表拒绝表外标识。
 *
 * <p><b>与具体实现解绑（R-T4-F6）</b>：构建器由构造时注入的 {@link Supplier} 创建，
 * 本类的<b>装配主路径</b>不构造任何具体构建器实现。
 * 能力只依赖 spi 的
 * {@link io.github.itaudio.agentplatform.spi.capability.PlatformAgentBuilder} 契约 ——
 * 框架实现（adapter）与纯 SPI 替身都能装配记忆、权限、追踪这些能力，
 * 能力契约不依赖任何具体实现。
 *
 * <p><b>便捷工厂</b>：{@link #withAdapterBuilder()} 是显式的便捷工厂，
 * 它以 adapter 的框架实现作为构建器来源 ——
 * 那是调用方主动选择的构造路径，而非本类的装配主路径。
 *
 * <p><b>端口解析在本类的装配流程内完成</b>：定义里声明了端口选择时，
 * 装配期即完成实现选择与<b>能力兼容性校验</b>，不满足则本次装配失败 ——
 * 能力不匹配若推迟到运行期，症状（检索结果为空）会远离病因。
 * 端口注册表是<b>可选依赖</b>：未注入时本类不做端口解析，
 * 定义里的端口选择也不会被静默忽略 —— 未注入注册表却声明了端口选择，
 * 同样在装配期失败（否则「声明了却没人实现」会被无声吞掉）。
 */
public final class DefaultCapabilityRegistry implements CapabilityRegistry {

    /** 已注册能力：能力标识 → 能力实现，保持注册顺序。 */
    private final Map<String, AgentCapability> capabilities = new LinkedHashMap<>();

    /** 构建器工厂 —— 每次装配产出一个全新的构建器。 */
    private final Supplier<AgentBuilder> builderFactory;

    /** 端口注册表 —— 可选依赖；为 {@code null} 表示未接入端口解析。 */
    private final PortRegistry portRegistry;

    /** 部署侧的显式配置 —— 端口标识 → 实现标识；为空表示无显式配置。 */
    private final Map<String, String> explicitConfig;

    /**
     * 构造注册表（不接入端口解析）。
     *
     * <p><b>保留这个构造路径</b>：既有调用方（端到端装配、守护测试）
     * 并未接入端口注册表，空注册表是一个<b>可达且有用</b>的状态 ——
     * 它们装配的定义里没有端口选择。
     *
     * @param builderFactory 构建器工厂；每次调用须产出<b>全新</b>的构建器
     */
    public DefaultCapabilityRegistry(Supplier<AgentBuilder> builderFactory) {
        this(builderFactory, null);
    }

    /**
     * 构造注册表，并接入端口注册表。
     *
     * @param builderFactory 构建器工厂；每次调用须产出<b>全新</b>的构建器
     * @param portRegistry 端口注册表；为 {@code null} 表示不接入端口解析
     */
    public DefaultCapabilityRegistry(
            Supplier<AgentBuilder> builderFactory, PortRegistry portRegistry) {
        this(builderFactory, portRegistry, null);
    }

    /**
     * 构造注册表，并接入端口注册表与部署侧显式配置。
     *
     * <p><b>为什么显式配置是注册表的构造参数</b>：
     * 「这个端口用哪个实现」是<b>本次部署</b>的环境事实，
     * 与注册表本身一样在装配期固定下来。
     * 放进构造期意味着解析口径从一开始就是确定的，
     * 而不是等到某次装配才临时决定。
     *
     * @param builderFactory  构建器工厂；每次调用须产出<b>全新</b>的构建器
     * @param portRegistry    端口注册表；为 {@code null} 表示不接入端口解析
     * @param explicitConfig  部署侧显式配置（端口标识 → 实现标识）；为 {@code null} 表示无
     */
    public DefaultCapabilityRegistry(
            Supplier<AgentBuilder> builderFactory,
            PortRegistry portRegistry,
            Map<String, String> explicitConfig) {
        if (builderFactory == null) {
            throw new IllegalArgumentException("构建器工厂不能为空");
        }
        this.builderFactory = builderFactory;
        this.portRegistry = portRegistry;
        this.explicitConfig = explicitConfig == null ? Map.of() : Map.copyOf(explicitConfig);
    }

    /**
     * 构造使用 adapter 框架实现的注册表。
     *
     * <p>便捷工厂：等价于 {@code new DefaultCapabilityRegistry(HarnessAgentBuilder::new)}。
     *
     * @return 注册表
     */
    public static DefaultCapabilityRegistry withAdapterBuilder() {
        return new DefaultCapabilityRegistry(HarnessAgentBuilder::new);
    }

    /**
     * 返回本注册表中<b>已注册</b>的能力标识集合，保持注册顺序。
     *
     * <p><b>它与「装配结果」是两件事</b>：
     * 注册表里有全部能力，但装配时只装配定义<b>显式声明过</b>的那几项。
     * 本方法回答的是「哪些能力可被装配」，不回答「本次装配了哪些」。
     *
     * <p><b>为什么需要这个出口</b>：部署侧与守护测试都需要回答
     * 「这份注册表齐不齐」—— 齐不齐决定脚手架生成的工程能不能装起来。
     * 没有这个出口的话，唯一的办法是反射读私有字段，
     * 那是把实现细节当契约用。
     *
     * @return 已注册的能力标识集合
     */
    public Set<String> registeredCapabilityIds() {
        return Set.copyOf(capabilities.keySet());
    }

    @Override
    public void register(AgentCapability capability) {
        if (capability == null) {
            throw new IllegalArgumentException("能力实现不能为空");
        }
        String capabilityId = capability.id();
        if (capabilityId == null || capabilityId.isBlank()) {
            throw new IllegalArgumentException("能力标识不能为空");
        }
        if (!CapabilityConfigSchema.isKnownCapability(capabilityId)) {
            throw new IllegalArgumentException("能力标识不在契约全表内: " + capabilityId
                    + "（合法标识见 CapabilityConfigSchema.CAPABILITY_IDS）");
        }
        if (capabilities.containsKey(capabilityId)) {
            throw new IllegalArgumentException("能力标识重复注册: " + capabilityId);
        }
        capabilities.put(capabilityId, capability);
    }

    @Override
    public CapabilityAssembly assemble(AgentSpec spec, CapabilityContext context) {
        if (spec == null) {
            throw new IllegalArgumentException("智能体定义不能为空");
        }
        if (context == null) {
            throw new IllegalArgumentException("装配上下文不能为空");
        }

        // ① 取出定义声明的能力标识（保持声明顺序）
        List<String> declaredIds = declaredCapabilityIds(spec);

        // ② 逐个检查是否已注册
        for (String capabilityId : declaredIds) {
            if (!capabilities.containsKey(capabilityId)) {
                throw new CapabilityNotRegisteredException(capabilityId);
            }
        }

        // ③ 按依赖关系做稳定拓扑排序
        List<String> orderedIds = TopologicalSorter.sort(
                declaredIds,
                id -> capabilities.get(id).requires(),
                new ArrayList<>(capabilities.keySet()));

        // ④ 检查每个已声明能力的依赖是否都在声明集合内（传递地检查）
        Set<String> declaredSet = new LinkedHashSet<>(declaredIds);
        for (String capabilityId : orderedIds) {
            for (String requiredId : capabilities.get(capabilityId).requires()) {
                if (!declaredSet.contains(requiredId)) {
                    throw new CapabilityMissingException(capabilityId, requiredId);
                }
            }
        }

        // ⑤ 两两检查互斥关系（对称检测：A 声明互斥 B 即视为冲突）
        checkConflicts(declaredIds);

        // ⑤′ 端口解析与能力兼容性校验 ——
        // 放在能力装配**之前**：端口能力不匹配时，能力尚未 apply，
        // 不存在「已装配一半」的状态需要回滚。
        List<PortResolution> portResolutions = resolvePorts(spec);

        // ⑥ 本次装配独占的构建器与片段收集域 —— 保证幂等（R-T4）
        AgentBuilder builder = builderFactory.get();
        if (builder == null) {
            throw new IllegalStateException("构建器工厂产出了 null");
        }
        AssemblyFragments domain = new AssemblyFragments(context, spec);

        // ⑥′ 每次装配开始前重置全部已注册能力的装配态 ——
        // 能力实例长期存活，其「本次是否被装配」的状态必须按装配周期刷新，
        // 否则上一次被声明过的能力在本次未声明时仍会保留可用的读写入口。
        resetAssemblyState();

        // ⑦ 基础系统提示词作为 BASE 片段进入本次装配的片段域
        contributeBasePrompt(spec, domain);

        // ⑧ 在能力装配之前写入名称与模型 —— 使能力看到最终生效的取值
        applyIdentity(spec, builder);

        // ⑨ 逐个校验并装配
        List<AgentCapability> assembled = new ArrayList<>(orderedIds.size());
        // 已装配能力集合 —— 供追踪能力自动产出平台侧属性（R-T4-F3）。
        // 必须在逐个 apply 之前注入：追踪能力的 apply 会读取它。
        publishEnabledCapabilities(orderedIds);
        try {
            for (String capabilityId : orderedIds) {
                AgentCapability capability = capabilities.get(capabilityId);
                CapabilityContext child = domain.child(capability.id());
                capability.validate(child);
                capability.apply(child, builder);
                assembled.add(capability);
            }
        } catch (RuntimeException failure) {
            // 装配失败 —— 回滚。
            //
            // 失败前已有若干能力 apply 成功（装配态为「已装配」）。
            // 若不回滚，装配失败后这些能力仍持有可用的读写入口，
            // 于是「装配失败 SHALL NOT 产生可运行的智能体实例」与
            // 「未声明的记忆层不产生任何存储与读写行为」两条约束同时被破坏 ——
            // 装配没有产出智能体实例，但记忆层却仍然完全可用。
            //
            // 回滚方式是对全部已注册能力再调一次 onAssemblyStart：
            // 所有能力一致回到「未装配」态，不留「半装配」的污染。
            // 该钩子按契约是幂等的 —— 实现方只需把装配期状态复位为「未装配」。
            resetAssemblyState();
            throw failure;
        }

        // ⑩ 构造装配结果
        return new ImmutableAssembly(assembled, builder, domain.promptFragments(), portResolutions);
    }

    /**
     * 解析定义里的端口选择并校验能力兼容性。
     *
     * <p><b>未接入端口注册表却声明了端口选择时必须失败</b>：
     * 静默忽略会让「我明明声明了实现，怎么装的是另一个」变成无解的谜题 ——
     * 而这是定义侧作者能自己发现的问题。
     *
     * @param spec 智能体定义
     * @return 端口解析结果列表；未声明端口选择时返回空列表
     * @throws IllegalStateException 未接入端口注册表却声明了端口选择时抛出
     */
    private List<PortResolution> resolvePorts(AgentSpec spec) {
        List<IntegrationSpec> integrations = spec.integrations();
        boolean declared = integrations != null && integrations.stream()
                .anyMatch(integration -> integration != null
                        && !integration.ports().isEmpty());
        // 端口来源有两处：定义里的声明，与部署侧的显式配置 ——
        // 两者都没有时本次不解析任何端口。
        if (!declared && explicitConfig.isEmpty()) {
            return List.of();
        }
        if (portRegistry == null) {
            throw new IllegalStateException(
                    "装配配置了端口（定义声明或部署配置），但装配未接入端口注册表 —— "
                            + "配置了却没人实现会被无声吞掉");
        }
        return new PortAssemblyResolver(
                portRegistry, contractGateOf(portRegistry), explicitConfig).resolve(integrations);
    }

    /**
     * 取出端口注册表上挂着的契约测试门禁（若有）。
     *
     * <p><b>为什么这样取而不是多传一个参数</b>：
     * 门禁与注册表是<b>同一份装配输入</b>的两面 ——
     * 「注册表里有哪些实现」与「哪些实现跑过契约测试」本来就是一件事的两问。
     * 让调用方再单独传一次门禁，等于允许「传的门禁和传的注册表不是一对」，
     * 那种错配的症状是「门禁说某实现已验证，但那个实现根本不在这个注册表里」。
     *
     * <p><b>为什么只对默认实现取</b>：
     * {@code PortRegistry} 是 SPI 契约，接口上不该出现门禁这种装配期设施
     * （SPI 只认端口描述）。因此这里做类型探测，
     * 第三方自定义注册表没有门禁时，门禁自然缺席。
     *
     * @param portRegistry 端口注册表
     * @return 契约测试门禁；注册表未挂载门禁时返回 {@code null}
     */
    private static PortContractGate contractGateOf(PortRegistry portRegistry) {
        if (portRegistry instanceof DefaultPortRegistry defaultRegistry) {
            return defaultRegistry.contractGate();
        }
        return null;
    }

    /**
     * 把<b>全部已注册</b>能力的装配态复位为「未装配」。
     *
     * <p><b>本方法在两条路径上被调用</b>：
     * <ul>
     *   <li><b>装配开始</b>：能力实例长期存活，上一次装配留下的
     *       「已装配」态必须按装配周期刷新，否则本次未声明的能力
     *       仍会保留可用的读写入口；</li>
     *   <li><b>装配失败</b>：失败前已 {@code apply} 成功的能力处于「已装配」态，
     *       回滚把它们一并复位，使全部能力一致回到「未装配」态。</li>
     * </ul>
     *
     * <p>本方法对全部已注册能力调用（不只是本次声明的那几个），
     * 因为「未声明」与「失败回滚」两条路径关心的是<b>全体</b>的一致状态。
     */
    private void resetAssemblyState() {
        for (AgentCapability capability : capabilities.values()) {
            capability.onAssemblyStart();
        }
    }

    /**
     * 把本次装配已启用的能力集合告知追踪能力（R-T4-F3）。
     *
     * <p>平台侧的 {@code agent.capabilities} 属性必须反映<b>实际装配</b>的能力集合，
     * 而不是定义里写了什么 —— 只有装配器知道最终生效的集合。
     *
     * <p>本方法对不实现该能力的能力无副作用（按类型判定，不引入新的 SPI 依赖）。
     *
     * @param orderedIds 已装配的能力标识（按装配顺序）
     */
    private void publishEnabledCapabilities(List<String> orderedIds) {
        for (String capabilityId : orderedIds) {
            AgentCapability capability = capabilities.get(capabilityId);
            if (capability instanceof io.github.itaudio.agentplatform.core.capability.tracing.TracingCapability
                    tracing) {
                tracing.enabledCapabilities(orderedIds);
            }
        }
    }

    /**
     * 把定义的基础系统提示词贡献为 {@code BASE} 片段。
     *
     * <p>由注册表而非调用方注入 —— 这样"直接调用注册表"与"经装配门面调用"
     * 得到完全相同的片段集合。
     *
     * @param spec 智能体定义
     * @param domain 本次装配的片段收集域
     */
    private static void contributeBasePrompt(AgentSpec spec, AssemblyFragments domain) {
        String basePrompt = spec.sysPrompt();
        if (basePrompt != null && !basePrompt.isBlank()) {
            domain.contributePrompt(PromptPriority.BASE, basePrompt);
        }
    }

    /**
     * 把定义的身份与模型写入构建器。
     *
     * <p>在能力 {@code apply} <b>之前</b>写入，使能力看到的是最终生效的
     * 名称与模型，并可在其上覆盖。缺失项<b>跳过</b>，不把 {@code null} 透传给框架。
     *
     * @param spec 智能体定义
     * @param builder 构建器
     */
    private static void applyIdentity(AgentSpec spec, AgentBuilder builder) {
        Metadata metadata = spec.metadata();
        if (metadata != null && metadata.name() != null && !metadata.name().isBlank()) {
            builder.name(metadata.name());
        }
        ModelSpec model = spec.model();
        if (model != null && model.model() != null && !model.model().isBlank()) {
            builder.model(resolveModelId(model));
        }
    }

    /**
     * 解析传给框架的模型标识。
     *
     * <p><b>为什么必须补厂商前缀</b>：框架按 {@code <厂商>:.+} 的形式匹配厂商提供方
     * （如 {@code openai:.+}、{@code dashscope:.+}），只有<b>带前缀</b>的标识才匹配得到。
     * 而 {@code model.provider} 是平台自己的字段 —— 平台从不把它拼到 {@code model.model} 前面，
     * 于是定义里写 {@code model: gpt-4o} 会在装配期得到「模型未找到」，
     * 而写 {@code model: openai:gpt-4o} 才对。
     *
     * <p><b>补全规则</b>：
     * <ul>
     *   <li>标识<b>已带</b>前缀（第一个冒号之前有内容）—— 原样使用，
     *       不重复拼接。用户显式写的前缀优先于 {@code model.provider}，
     *       否则「声明的厂商」与「实际用的厂商」会静默不一致；</li>
     *   <li>标识<b>没有</b>前缀，而 {@code model.provider} 有值 —— 补成
     *       {@code <provider>:<model>}；</li>
     *   <li>两者都没有可用值 —— 原样使用，交由框架报错。</li>
     * </ul>
     *
     * @param model 模型声明
     * @return 传给框架的模型标识
     */
    private static String resolveModelId(ModelSpec model) {
        String modelId = model.model().trim();
        if (hasProviderPrefix(modelId)) {
            return modelId;
        }
        String provider = model.provider();
        if (provider == null || provider.isBlank()) {
            return modelId;
        }
        String trimmedProvider = provider.trim();
        // provider 里若已带冒号（如 "openai:gpt-4o"），它本身就是完整标识的前缀部分 ——
        // 直接拼接会把标识拼坏，因此这种情况按「已带前缀」处理。
        if (trimmedProvider.indexOf(':') >= 0) {
            return modelId;
        }
        return trimmedProvider + ":" + modelId;
    }

    /**
     * 判断模型标识是否已带厂商前缀。
     *
     * @param modelId 模型标识
     * @return 带前缀时返回 {@code true}
     */
    private static boolean hasProviderPrefix(String modelId) {
        int separator = modelId.indexOf(':');
        return separator > 0 && separator < modelId.length() - 1;
    }

    /**
     * 检查声明的能力集合中是否存在互斥的能力对。
     *
     * <p>检测是<b>对称</b>的：只要 A 的互斥集合中含有 B（或反之），
     * 同时声明 A 与 B 即判为冲突 —— 不要求双方互相声明。
     *
     * @param declaredIds 已声明的能力标识
     */
    private void checkConflicts(List<String> declaredIds) {
        for (int i = 0; i < declaredIds.size(); i++) {
            String first = declaredIds.get(i);
            Set<String> firstConflicts = capabilities.get(first).conflictsWith();
            for (int j = i + 1; j < declaredIds.size(); j++) {
                String second = declaredIds.get(j);
                if (firstConflicts.contains(second) || capabilities.get(second).conflictsWith().contains(first)) {
                    throw new CapabilityConflictException(first, second);
                }
            }
        }
    }

    /**
     * 取出定义声明的能力标识，保持声明顺序并去重。
     *
     * @param spec 智能体定义
     * @return 能力标识列表
     */
    private static List<String> declaredCapabilityIds(AgentSpec spec) {
        List<String> ids = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (CapabilitySpec capabilitySpec : spec.capabilities()) {
            String capabilityId = capabilitySpec.id();
            if (capabilityId != null && seen.add(capabilityId)) {
                ids.add(capabilityId);
            }
        }
        return ids;
    }

    /**
     * 不可变的装配结果。
     *
     * @param capabilities 装配进来的能力，按装配顺序
     * @param builder 本次装配使用的构建器
     * @param promptFragments 本次装配收集到的提示词片段
     * @param portResolutions 本次装配的端口解析结果；缺省时视为空列表
     */
    private record ImmutableAssembly(
            List<AgentCapability> capabilities,
            AgentBuilder builder,
            List<PromptFragment> promptFragments,
            List<PortResolution> portResolutions) implements CapabilityAssembly {

        /**
         * 规范化构造：列表缺省时视为空列表。
         */
        ImmutableAssembly {
            capabilities = capabilities == null ? List.of() : List.copyOf(capabilities);
            promptFragments = promptFragments == null ? List.of() : List.copyOf(promptFragments);
            portResolutions = portResolutions == null ? List.of() : List.copyOf(portResolutions);
        }

        @Override
        public List<PortResolution> portResolutions() {
            return portResolutions;
        }
    }
}
