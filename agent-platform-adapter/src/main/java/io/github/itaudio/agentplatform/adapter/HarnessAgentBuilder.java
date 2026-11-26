package io.github.itaudio.agentplatform.adapter;

import io.github.itaudio.agentplatform.adapter.mcp.McpFrameworkTool;
import io.github.itaudio.agentplatform.spi.capability.AgentBuilder;
import io.github.itaudio.agentplatform.spi.capability.CapabilityConfig;
import io.github.itaudio.agentplatform.spi.capability.PermissionPolicy;
import io.github.itaudio.agentplatform.spi.capability.PlatformAgentBuilder;
import io.github.itaudio.agentplatform.spi.capability.ShortTermMemoryPort;
import io.github.itaudio.agentplatform.spi.capability.SubAgentDeclaration;
import io.github.itaudio.agentplatform.spi.capability.SubAgentTraceSink;
import io.github.itaudio.agentplatform.spi.capability.TaskMemoryStore;
import io.github.itaudio.agentplatform.spi.capability.WorkingMemoryPort;
import io.github.itaudio.agentplatform.spi.mcp.McpToolDescriptor;
import io.github.itaudio.agentplatform.spi.mcp.McpToolInvoker;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.middleware.MiddlewareBase;
import io.agentscope.core.permission.PermissionContextState;
import io.agentscope.core.tool.AgentTool;
import io.agentscope.core.tool.ToolCallParam;
import io.agentscope.core.tool.Toolkit;
import io.agentscope.harness.agent.HarnessAgent;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;
import reactor.core.publisher.Mono;

/**
 * SPI 层 {@link AgentBuilder} 接口的 AgentScope 框架实现。
 *
 * <p>本类内部持有框架的 {@link HarnessAgent.Builder}，并把框架的 100+ 配置方法
 * 收敛为平台侧所需的少数几个动作（{@code name} / {@code sysPrompt} / {@code model} /
 * {@code tool}）。框架类型仅存在于本类的私有字段中，不出现在任何公开签名上。
 *
 * <p><b>框架构建器的取用方式</b>：仅通过<b>包级可见</b>的 {@link #frameworkBuilder()}
 * 暴露给同包的 {@link HarnessAgentFacade}。SPI 接口上不提供任何擦除访问器 ——
 * 否则等于在 SPI 上开一道绕过隔离层的门，下游模块可借此直接操作框架对象。
 *
 * <p><b>实现 {@link PlatformAgentBuilder}（R-T4-F6）</b>：本类实现平台侧构建契约，
 * 使 core 里的记忆、权限、追踪能力只依赖 SPI 接口 ——
 * 纯 SPI 替身也能装配这些能力，不必依赖 adapter 的具体类型。
 */
public final class HarnessAgentBuilder implements PlatformAgentBuilder {

    /** 框架构建器。框架类型不出现在本类的任何公开签名上。 */
    private final HarnessAgent.Builder frameworkBuilder;

    /** 框架工具容器，用于承接声明式工具。 */
    private final Toolkit toolkit;

    /** 已声明的工具标识 → 其配置，按声明顺序保留。 */
    private final Map<String, CapabilityConfig> declaredTools = new LinkedHashMap<>();

    /**
     * 已登记的子智能体声明清单，按登记顺序保留。<b>累积</b>语义：
     * 多次登记不同清单时为各次登记的合并结果。未登记时为空清单。
     */
    private List<SubAgentDeclaration> declaredSubAgents = List.of();

    /** 已登记的子智能体留痕出口；未登记时为 {@code null}。 */
    private SubAgentTraceSink subAgentTraceSink;

    /** 已设置的系统提示词；未设置时为 {@code null}。 */
    private String sysPrompt;

    /** 已设置的名称；未设置时为 {@code null}。 */
    private String name;

    /** 已设置的模型标识；未设置时为 {@code null}。 */
    private String model;

    /** 平台侧的权限规则视图；未设置权限策略时为 {@code null}。 */
    private PermissionRules permissionRules;

    /**
     * 平台侧的已知工具名清单 —— 供「默认拒绝时逐个生成显式拒绝规则」使用。
     *
     * <p><b>为什么需要它</b>：MCP 工具是在 {@code mcpTools} 阶段才注册的，
     * 而权限上下文（{@code permissionPolicy} 阶段）还不知道它们 ——
     * 结果是「默认拒绝」时 MCP 工具拿不到显式 deny 规则，
     * 框架侧只靠 {@code DONT_ASK} 兜底（审计原因是「用户不可用」，
     * 而非「平台策略拒绝」）。
     * 本清单让 MCP 工具名也能进入框架权限上下文（R-T4-F2 的一致要求）。
     */
    private final List<String> knownToolNames = new ArrayList<>();

    /** 框架的权限上下文；未设置权限策略时为 {@code null}。框架类型不出现在公开签名上。 */
    private PermissionContextState permissionContext;

    /** 已挂载的中间件数量 —— 供平台侧观察追踪中间件是否已挂载。 */
    private int middlewareCount;

    /** 智能体就绪后的运行期钩子 —— 供平台侧能力在运行期触达智能体状态。 */
    private final List<Consumer<AgentStateAccessor>> readyHooks = new ArrayList<>();

    /** 会话标识 → 框架状态提供者；智能体就绪前为 {@code null}。 */
    private volatile Function<String, io.agentscope.core.state.AgentState> stateProvider;

    /** 短期记忆端口 —— 延迟绑定到框架状态。 */
    private final FrameworkShortTermMemoryPort shortTermMemoryPort =
            new FrameworkShortTermMemoryPort(this::resolveState);

    /** 工作记忆端口 —— 按注入的键值存储创建；延迟绑定到框架状态。 */
    private volatile FrameworkWorkingMemoryPort workingMemoryPort;

    /**
     * 解析指定会话的框架状态。
     *
     * <p>智能体就绪前状态提供者尚未接入 —— 此时返回 {@code null}，
     * 端口据此表现为「无状态语义」（读为空、写忽略），不抛异常。
     *
     * @param sessionId 会话标识
     * @return 框架状态；不可用时为 {@code null}
     */
    private io.agentscope.core.state.AgentState resolveState(String sessionId) {
        Function<String, io.agentscope.core.state.AgentState> provider = this.stateProvider;
        if (provider == null) {
            return null;
        }
        return provider.apply(sessionId);
    }

    /**
     * 以默认模型与默认工具容器创建构建器。
     *
     * <p>工具容器在构造时即挂到框架构建器上 —— 如此一来，无论是否声明过工具，
     * 构建器自身都是自洽的，不依赖调用方在别处补挂。
     */
    public HarnessAgentBuilder() {
        this.frameworkBuilder = HarnessAgent.builder();
        this.toolkit = new Toolkit();
        this.frameworkBuilder.toolkit(this.toolkit);
    }

    @Override
    public HarnessAgentBuilder name(String name) {
        this.name = name;
        frameworkBuilder.name(name);
        return this;
    }

    @Override
    public HarnessAgentBuilder sysPrompt(String sysPrompt) {
        this.sysPrompt = sysPrompt;
        frameworkBuilder.sysPrompt(sysPrompt);
        return this;
    }

    @Override
    public HarnessAgentBuilder model(String model) {
        this.model = model;
        frameworkBuilder.model(model);
        return this;
    }

    /**
     * 返回已设置的系统提示词。
     *
     * <p>框架的 {@code HarnessAgent.Builder} 不提供系统提示词的读取入口，
     * 而装配期需要断言"合成结果确实被写入了构建器"——
     * 故此处自行记录一份，与框架侧写入同步。
     *
     * <p><b>用途是装配期可观测性</b>：返回值是纯 {@link String}，
     * 不引入任何框架类型，Task 2 的隔离保证不受影响。
     *
     * @return 系统提示词；未设置时为 {@code null}
     */
    public String sysPrompt() {
        return sysPrompt;
    }

    /**
     * 返回已设置的名称。
     *
     * <p><b>用途是装配期可观测性</b>：返回值是纯 {@link String}，
     * 不引入任何框架类型，Task 2 的隔离保证不受影响。
     *
     * @return 名称；未设置时为 {@code null}
     */
    public String name() {
        return name;
    }

    /**
     * 返回已设置的模型标识。
     *
     * <p><b>用途是装配期可观测性</b>：返回值是纯 {@link String}，
     * 不引入任何框架类型，Task 2 的隔离保证不受影响。
     *
     * @return 模型标识；未设置时为 {@code null}
     */
    public String model() {
        return model;
    }

    /**
     * 声明一个工具。
     *
     * <p>声明不会静默丢弃：工具标识与其配置被完整记录在
     * {@link #declaredTools()} 中，同时在框架 {@link Toolkit} 上注册一个同名占位工具，
     * 使模型在运行期能看见该工具的存在（工具的真实行为由后续装配期绑定）。
     *
     * @param toolId 工具标识
     * @param config 工具配置
     * @return 当前构建器
     */
    @Override
    public HarnessAgentBuilder tool(String toolId, CapabilityConfig config) {
        declaredTools.put(toolId, config);
        toolkit.registerAgentTool(new DeclaredToolPlaceholder(toolId, config));
        return this;
    }

    /**
     * 设置平台侧的权限策略。
     *
     * <p>该方法只接受平台侧类型（{@link PermissionPolicy} 与字符串工具名），
     * 框架的权限上下文由 {@link PermissionFacade} 在包内构造并挂载 ——
     * 框架类型不出现在本方法的任何签名上。
     *
     * @param policy  默认权限策略；不可为 {@code null}
     * @param perTool 按工具声明的策略；可为 {@code null}（视为无显式规则）
     * @return 当前构建器
     * @throws IllegalArgumentException 策略为 {@code null} 时抛出
     */
    @Override
    public HarnessAgentBuilder permissionPolicy(
            PermissionPolicy policy, Map<String, PermissionPolicy> perTool) {
        return PermissionFacade.apply(this, policy, perTool, List.copyOf(knownToolNames));
    }

    /**
     * 设置平台侧的权限策略，并声明已知工具名清单。
     *
     * <p>默认策略为 {@link PermissionPolicy#DENY} 时，
     * 已知工具清单中的每个工具都会获得一条<b>显式拒绝规则</b> ——
     * 拒绝原因记录为「平台策略拒绝」，而非「用户不可用」（R-T4-F2）。
     *
     * @param policy  默认权限策略；不可为 {@code null}
     * @param perTool 按工具声明的策略；可为 {@code null}
     * @param knownTools 已知工具名清单；可为 {@code null}
     * @return 当前构建器
     * @throws IllegalArgumentException 策略为 {@code null} 时抛出
     */
    public HarnessAgentBuilder permissionPolicy(
            PermissionPolicy policy, Map<String, PermissionPolicy> perTool, List<String> knownTools) {
        rememberKnownTools(knownTools);
        return PermissionFacade.apply(this, policy, perTool, knownTools);
    }

    /**
     * 记住已知工具名清单 —— 供 {@link #mcpTools} 重建权限上下文时合并使用。
     *
     * <p><b>包级可见</b>：仅供同包的 {@link PermissionFacade} 调用。
     *
     * @param toolNames 工具名清单；可为 {@code null}
     */
    void rememberKnownTools(List<String> toolNames) {
        if (toolNames == null) {
            return;
        }
        for (String toolName : toolNames) {
            if (toolName != null && !toolName.isBlank() && !knownToolNames.contains(toolName)) {
                knownToolNames.add(toolName);
            }
        }
    }

    /**
     * 启用链路追踪。
     *
     * <p>由 {@link TracingFacade} 把框架的 OpenTelemetry 追踪中间件挂到构建器上；
     * 框架类型不出现在本方法的任何签名上。幂等：重复调用只挂载一次。
     *
     * @return 当前构建器
     */
    @Override
    public HarnessAgentBuilder tracing() {
        return TracingFacade.apply(this);
    }

    /**
     * 返回平台侧的权限规则视图。
     *
     * <p><b>用途是装配期可观测性</b>：core 层的能力实现需要确认权限策略已生效，
     * 而框架的权限上下文不得出现在公开签名上，故此处只暴露框架无关的规则投影。
     *
     * @return 权限规则视图；未设置权限策略时为 {@code null}
     */
    public PermissionRules permissionRules() {
        return permissionRules;
    }

    /**
     * 返回追踪中间件是否已挂载。
     *
     * <p><b>用途是装配期可观测性</b>：core 层断言「追踪能力确实挂上了中间件」，
     * 而不必接触框架的中间件类型。
     *
     * @return 是否已挂载追踪中间件
     */
    public boolean tracingAttached() {
        return middlewareCount > 0;
    }

    /**
     * 返回已挂载的中间件数量。
     *
     * <p><b>用途是装配期可观测性</b>：框架中间件类型不得出现在公开签名上，
     * 故只暴露数量。
     *
     * @return 中间件数量
     */
    public int middlewareCount() {
        return middlewareCount;
    }

    /**
     * 登记「智能体就绪」运行期钩子。
     *
     * <p><b>为什么需要它</b>：能力的 {@code apply} 在<b>装配期</b>执行，
     * 此时智能体实例尚不存在，能力无从触达框架的智能体状态。
     * 本钩子把「智能体构建完成」这一刻的时机交给能力，
     * 使记忆类能力能在运行期真正读写短期记忆 ——
     * 而 {@link #shortTermMemory()} / {@link #workingMemory(TaskMemoryStore)} 返回的端口
     * 是框架无关的 SPI 契约，故 core 层使用它们不构成框架越界。
     *
     * <p>钩子在 {@link HarnessAgentFacade#create} 构造门面时触发，
     * 即智能体构建完成之后、调用方取用句柄之前。
     *
     * @param hook 运行期钩子；不可为 {@code null}
     * @return 当前构建器
     * @throws IllegalArgumentException 钩子为 {@code null} 时抛出
     */
    @Override
    public HarnessAgentBuilder onAgentReady(Runnable hook) {
        if (hook == null) {
            throw new IllegalArgumentException("智能体就绪钩子不能为空");
        }
        this.readyHooks.add(accessor -> hook.run());
        return this;
    }

    /**
     * 返回短期记忆端口。
     *
     * <p><b>延迟绑定</b>：返回的端口在智能体构建完成后才指向真实的框架状态载体；
     * 在此之前调用读写方法落到「无状态」语义（读为空、写忽略），不抛异常。
     *
     * @return 短期记忆端口
     */
    @Override
    public ShortTermMemoryPort shortTermMemory() {
        return shortTermMemoryPort;
    }

    /**
     * 返回工作记忆端口。
     *
     * <p><b>延迟绑定</b>：与 {@link #shortTermMemory()} 同理。
     *
     * <p><b>键值存储注入</b>：端口的键值中间态落在调用方传入的
     * {@code store} 上 —— 端口与能力持有的是同一份数据。
     * 重复调用会返回<b>同一个</b>端口实例（以首次注入的存储为准），
     * 避免同一能力里出现两个操作不同数据的端口。
     *
     * @param store 任务级键值中间态存储；不可为 {@code null}
     * @return 工作记忆端口
     * @throws IllegalArgumentException 存储为 {@code null} 时抛出
     */
    @Override
    public WorkingMemoryPort workingMemory(TaskMemoryStore store) {
        if (store == null) {
            throw new IllegalArgumentException("任务级记忆存储不能为空");
        }
        FrameworkWorkingMemoryPort existing = this.workingMemoryPort;
        if (existing == null) {
            synchronized (this) {
                existing = this.workingMemoryPort;
                if (existing == null) {
                    existing = new FrameworkWorkingMemoryPort(this::resolveState, store);
                    this.workingMemoryPort = existing;
                }
            }
        }
        return existing;
    }

    /**
     * 返回已登记的智能体就绪钩子。
     *
     * <p><b>包级可见</b>：仅供同包的 {@link HarnessAgentFacade} 触发。
     *
     * @return 钩子列表
     */
    List<Consumer<AgentStateAccessor>> readyHooks() {
        return List.copyOf(readyHooks);
    }

    /**
     * 绑定会话状态提供者。
     *
     * <p><b>包级可见</b>：仅供同包的 {@link HarnessAgentFacade} 在智能体构建完成后调用。
     * 绑定之后，{@link #shortTermMemory()} 与 {@link #workingMemory(TaskMemoryStore)} 返回的端口
     * 才真正指向框架状态。
     *
     * @param provider 会话标识 → 框架状态；可为 {@code null}（解除绑定）
     */
    void bindStateProvider(Function<String, io.agentscope.core.state.AgentState> provider) {
        this.stateProvider = provider;
    }

    /**
     * 记录平台侧的权限规则视图。
     *
     * <p><b>包级可见</b>：仅供同包的 {@link PermissionFacade} 使用。
     *
     * @param rules 权限规则视图
     */
    void applyPermissionRules(PermissionRules rules) {
        this.permissionRules = rules;
    }

    /**
     * 把框架的权限上下文挂到框架构建器上。
     *
     * <p><b>包级可见</b>：{@link PermissionContextState} 是框架类型，
     * 不得出现在任何公开签名上（由 {@code AdapterBoundaryTest} 守护）。
     *
     * @param context 框架权限上下文
     */
    void applyPermissionContext(PermissionContextState context) {
        if (context != null) {
            this.permissionContext = context;
            this.frameworkBuilder.permissionContext(context);
        }
    }

    /**
     * 返回框架的权限上下文。
     *
     * <p><b>包级可见</b>：{@link PermissionContextState} 是框架类型，
     * 不得出现在任何公开签名上（由 {@code AdapterBoundaryTest} 守护）。
     * 供同包的测试与门面观察映射结果。
     *
     * @return 框架权限上下文；未设置时为 {@code null}
     */
    PermissionContextState permissionContext() {
        return permissionContext;
    }

    /**
     * 把框架中间件挂到框架构建器上。
     *
     * <p><b>包级可见</b>：{@link MiddlewareBase} 是框架类型，
     * 不得出现在任何公开签名上（由 {@code AdapterBoundaryTest} 守护）。
     *
     * @param middleware 框架中间件
     */
    void attachMiddleware(MiddlewareBase middleware) {
        if (middleware == null) {
            return;
        }
        this.frameworkBuilder.middleware(middleware);
        this.middlewareCount++;
    }

    /**
     * 返回框架构建器。
     *
     * <p><b>包级可见</b>：框架类型不得出现在任何公开签名上，
     * 仅供同包的 {@link HarnessAgentFacade} 在装配时取用。
     *
     * @return 框架构建器
     */
    HarnessAgent.Builder frameworkBuilder() {
        return frameworkBuilder;
    }

    /**
     * 注册来自外部 MCP 服务器的工具。
     *
     * <p><b>框架接线在 adapter 内完成</b>：本方法把平台侧的工具描述
     * 转成框架的 {@code AgentTool}，挂到框架工具容器上。
     * 框架类型不出现在本方法的签名上 —— 签名只有平台契约类型。
     *
     * <p><b>重名即拒绝</b>：框架工具容器中已存在同名工具时，
     * 本方法抛出并指明冲突的工具名 —— 与 core 侧的冲突检测形成双保险
     * （core 检测 MCP 工具之间与智能体自身声明工具之间的冲突；
     * 本方法检测与框架容器中已有工具的冲突）。
     *
     * @param tools   待注册的工具描述列表；不可为 {@code null}
     * @param invoker 工具调用器；不可为 {@code null}
     * @return 当前构建器
     * @throws IllegalArgumentException 参数为 {@code null} 时抛出
     * @throws IllegalStateException 工具名与已注册工具冲突时抛出
     */
    @Override
    public HarnessAgentBuilder mcpTools(List<McpToolDescriptor> tools, McpToolInvoker invoker) {
        if (tools == null) {
            throw new IllegalArgumentException("MCP 工具清单不能为空");
        }
        if (invoker == null) {
            throw new IllegalArgumentException("MCP 工具调用器不能为空");
        }
        for (McpToolDescriptor descriptor : tools) {
            String toolName = descriptor.qualifiedName();
            if (toolkit.getTool(toolName) != null) {
                throw new IllegalStateException(
                        "MCP 工具名冲突: " + toolName + " 与已注册的工具重名，拒绝注册");
            }
            toolkit.registerAgentTool(new McpFrameworkTool(descriptor, invoker));
            // MCP 工具名进入已知工具清单 ——
            // 「默认拒绝」时它们同样拿到显式 deny 规则（R-T4-F2）。
            if (!knownToolNames.contains(toolName)) {
                knownToolNames.add(toolName);
            }
        }
        // 权限上下文若已建立，需按新的已知工具清单重建 ——
        // 否则 MCP 工具在框架侧只受 DONT_ASK 兜底，
        // 审计原因是「用户不可用」而非「平台策略拒绝」。
        rebuildPermissionContext();
        return this;
    }

    /**
     * 登记子智能体声明。
     *
     * <p><b>框架接线在 adapter 内完成</b>：本方法把平台侧的子智能体声明
     * 经 {@link SubAgentBridge} 翻译成框架的
     * {@code io.agentscope.harness.agent.subagent.SubagentDeclaration}，
     * 再交给框架的 {@code HarnessAgent.Builder#subagents(...)} 完成后续装配
     * （框架侧的中间件挂载、任务仓储接线等由框架内部完成，
     * 平台侧不重复实现）。
     *
     * <p><b>框架类型不出现在本方法的签名上</b> —— 签名只有平台契约类型。
     *
     * <p><b>幂等由平台侧保证</b>：框架的 {@code HarnessAgent.Builder#subagents(...)}
     * 是<b>追加</b>语义（{@code List.addAll}）—— 重复调用会把同一批声明
     * 再追加一遍，框架侧不提供去重。
     * 因此本方法在调用框架之前先做<b>清单判等</b>：
     * 已登记过<b>同一份</b>清单时直接返回，平台侧与框架侧都不发生变化；
     * 传入<b>不同</b>清单时追加，并把平台侧的观察投影同步为累积后的完整清单
     * （框架累积了 A 再 B，平台侧也是 [A, B]）——
     * 否则平台侧观察投影与框架实际登记会漂移。
     *
     * <p><b>为什么判等用清单相等</b>：{@link SubAgentDeclaration} 是 record，
     * 元素按值相等，清单相等即「同一份清单」——
     * 这正是「重复登记同一批子智能体」的判定依据。
     *
     * @param subAgents 子智能体声明清单；可为 {@code null} 或空（视为无子智能体）
     * @return 当前构建器
     */
    @Override
    public HarnessAgentBuilder subagents(List<SubAgentDeclaration> subAgents) {
        if (subAgents == null || subAgents.isEmpty()) {
            return this;
        }
        // 同一份清单已被登记过 —— 不重复向框架追加，
        // 否则框架侧会出现重复的子智能体登记。
        if (this.declaredSubAgents.equals(subAgents)) {
            return this;
        }
        this.frameworkBuilder.subagents(SubAgentBridge.translateAll(subAgents));
        // 平台侧的观察投影必须是累积后的完整清单 ——
        // 框架侧是追加语义，若平台侧只记「最后一次」，两侧就会漂移。
        List<SubAgentDeclaration> merged = new ArrayList<>(this.declaredSubAgents);
        merged.addAll(subAgents);
        this.declaredSubAgents = List.copyOf(merged);
        return this;
    }

    /**
     * 登记子智能体调用留痕的出口。
     *
     * <p><b>框架接线在 adapter 内完成</b>：本方法挂载框架的留痕中间件，
     * 由它把「派发子智能体」这一动作翻译成平台留痕事实。
     * 框架类型不出现在本方法的签名上 —— 签名只有平台契约类型。
     *
     * <p><b>幂等</b>：重复登记只挂载一次中间件 ——
     * 否则同一构建器上会有两个留痕通道，一次派发产生两条留痕。
     *
     * @param sink 留痕出口；可为 {@code null}（视为不留痕，不挂载中间件）
     * @return 当前构建器
     */
    @Override
    public HarnessAgentBuilder subAgentTraceSink(SubAgentTraceSink sink) {
        if (sink == null) {
            return this;
        }
        if (this.subAgentTraceSink != null) {
            // 已有留痕通道 —— 不重复挂载。
            return this;
        }
        this.subAgentTraceSink = sink;
        this.attachMiddleware(new SubAgentTraceMiddleware(
                new SubAgentCallTraceBridge(sink), this::resolveRunId));
        return this;
    }

    /**
     * 解析框架运行上下文中的平台运行标识。
     *
     * <p><b>为什么取框架的会话标识</b>：平台的运行标识与会话标识同源 ——
     * 一次运行对应一个会话；框架的运行上下文携带的正是这个标识。
     * 取不到时返回 {@code null}，留痕随之跳过（不留指向不明的记录）。
     *
     * @param runtimeContext 框架运行上下文；可为 {@code null}
     * @return 平台运行标识；取不到时为 {@code null}
     */
    private String resolveRunId(io.agentscope.core.agent.RuntimeContext runtimeContext) {
        if (runtimeContext == null) {
            return null;
        }
        return runtimeContext.getSessionId();
    }

    /**
     * 返回已登记的子智能体声明清单。
     *
     * <p><b>可观察性</b>：供 core 侧断言「装配后构建器上确实登记了子智能体」，
     * 以及供测试校验登记顺序与幂等性。返回的是<b>平台类型</b>，不含框架类型。
     *
     * <p><b>与框架侧保持一致</b>：本投影与框架构建器里的实际登记是同一批声明，
     * 框架侧追加多少，本方法就返回多少。
     *
     * @return 子智能体声明清单；未登记时返回空清单
     */
    public List<SubAgentDeclaration> declaredSubAgents() {
        return this.declaredSubAgents;
    }

    /**
     * 按当前规则与已知工具清单重建框架权限上下文。
     *
     * <p><b>幂等</b>：未设置权限策略时不做任何事。
     */
    private void rebuildPermissionContext() {
        if (permissionRules == null) {
            return;
        }
        this.permissionContext = PermissionFacade.toContext(permissionRules, List.copyOf(knownToolNames));
        this.frameworkBuilder.permissionContext(this.permissionContext);
    }

    /**
     * 返回框架工具容器。
     *
     * <p>包级可见：工具容器本身是框架类型，不得出现在公开 API 上；
     * 仅供 adapter 包内部（以及验证工具注册结果的同包测试）使用。
     *
     * @return 框架工具容器
     */
    Toolkit toolkit() {
        return toolkit;
    }

    /**
     * 返回已声明的工具标识，按声明顺序。
     *
     * @return 工具标识列表
     */
    public List<String> declaredToolIds() {
        return List.copyOf(new ArrayList<>(declaredTools.keySet()));
    }

    /**
     * 返回已声明的工具及其配置，按声明顺序。
     *
     * @return 工具标识 → 配置
     */
    public Map<String, CapabilityConfig> declaredTools() {
        return Map.copyOf(declaredTools);
    }

    /**
     * 声明式工具的占位实现。
     *
     * <p>框架的 {@link Toolkit#registerAgentTool(AgentTool)} 接受任意
     * {@link AgentTool} 实现，工具名由 {@link AgentTool#getName()} 在运行期给出 ——
     * 这正是声明式工具所需的形态（工具标识在装配期才确定，无法用编译期常量标注）。
     *
     * <p>占位工具使声明的工具在框架侧真实可见（模型能看见工具名与描述），
     * 而调用时返回<b>错误形状</b>的工具结果（{@code ToolResultState.ERROR}）——
     * 框架运行时会把 ERROR 映射为 {@code ActionObservation.Status.FAILED}。
     * 若返回成功形状，「尚未绑定实现」会被下游与模型当作正常工具输出消费掉，
     * 未绑定状态将被静默吞掉。真实行为在装配期由 capability 绑定覆盖。
     */
    private static final class DeclaredToolPlaceholder implements AgentTool {

        /** 工具标识。 */
        private final String toolId;

        /** 工具配置，可为空。 */
        private final CapabilityConfig config;

        /**
         * 构造占位工具。
         *
         * @param toolId 工具标识
         * @param config 工具配置，可为空
         */
        DeclaredToolPlaceholder(String toolId, CapabilityConfig config) {
            this.toolId = toolId;
            this.config = config;
        }

        @Override
        public String getName() {
            return toolId;
        }

        @Override
        public String getDescription() {
            return "平台声明工具: " + toolId;
        }

        @Override
        public Map<String, Object> getParameters() {
            return Map.of(
                    "type", "object",
                    "properties", Map.of());
        }

        /**
         * 占位调用。
         *
         * <p>返回<b>错误形状</b>的工具结果（{@link ToolResultState#ERROR}），
         * 而非成功形状 —— 框架运行时会把 ERROR 状态映射为
         * {@code ActionObservation.Status.FAILED}。若返回成功形状，
         * 「尚未绑定实现」会被下游与模型当作正常工具输出消费掉，
         * 未绑定状态将被静默吞掉。
         *
         * @param param 工具调用参数
         * @return 错误形状的工具结果
         */
        @Override
        public Mono<ToolResultBlock> callAsync(ToolCallParam param) {
            String message = "工具 " + toolId + " 尚未绑定实现"
                    + (config == null || config.options().isEmpty() ? "" : "，配置: " + config.options());
            return Mono.just(ToolResultBlock.error(message));
        }
    }
}
