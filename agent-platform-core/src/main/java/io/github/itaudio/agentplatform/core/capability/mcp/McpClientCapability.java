package io.github.itaudio.agentplatform.core.capability.mcp;

import io.github.itaudio.agentplatform.core.capability.CapabilityConfigs;
import io.github.itaudio.agentplatform.spi.capability.AgentBuilder;
import io.github.itaudio.agentplatform.spi.capability.AgentCapability;
import io.github.itaudio.agentplatform.spi.capability.CapabilityContext;
import io.github.itaudio.agentplatform.spi.capability.ConfigKeyAwareCapability;
import io.github.itaudio.agentplatform.spi.capability.PermissionPolicy;
import io.github.itaudio.agentplatform.spi.capability.PlatformAgentBuilder;
import io.github.itaudio.agentplatform.core.capability.PlatformBuilders;
import io.github.itaudio.agentplatform.spi.mcp.McpAuditRecord;
import io.github.itaudio.agentplatform.spi.mcp.McpAuditSink;
import io.github.itaudio.agentplatform.spi.mcp.McpCallStatus;
import io.github.itaudio.agentplatform.spi.mcp.McpClient;
import io.github.itaudio.agentplatform.spi.mcp.McpClientFactory;
import io.github.itaudio.agentplatform.spi.mcp.McpRateLimiter;
import io.github.itaudio.agentplatform.spi.mcp.McpServerSpec;
import io.github.itaudio.agentplatform.spi.mcp.McpToolDescriptor;
import io.github.itaudio.agentplatform.spi.mcp.McpToolInvoker;
import io.github.itaudio.agentplatform.spi.mcp.McpToolInvoker;
import io.github.itaudio.agentplatform.spi.mcp.McpToolPolicy;
import io.github.itaudio.agentplatform.spi.mcp.McpToolResult;
import io.github.itaudio.agentplatform.spi.mcp.McpTransport;
import io.github.itaudio.agentplatform.spec.CapabilitySpec;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * MCP 客户端能力（{@code mcp.client}）—— 声明外部 MCP 服务器、连接、筛选工具并接入治理。
 *
 * <p><b>能力自身是入口，不是转发器</b>（Task 4 的教训）：
 * 调用方经本能力的 {@link #availableTools()} / {@link #invoke(String, Map)} /
 * {@link #auditRecords()} 操作 MCP 工具，不绕到 {@link McpClient} 实现去测。
 *
 * <p><b>装配期建立连接</b>：spec 要求
 * 「平台 SHALL 按声明建立连接并注册其工具」，且
 * 「标记为必需的服务器在连接失败时 SHALL 使装配失败，SHALL NOT 在缺少该服务器的情况下继续运行」。
 * 因此连接发生在 {@link #apply} 阶段；必需服务器连接失败即抛出并指明服务器名。
 *
 * <p><b>不静默降级</b>：必需服务器连接失败 → <b>装配期失败</b>，消息直指服务器名；
 * 非必需服务器连接失败 → <b>记录失败</b>（审计动作 {@code mcp.connect.failed}）
 * 并<b>按配置继续</b>（{@code onServerFailure}）。
 *
 * <p><b>工具名带命名空间前缀</b>：spec 要求
 * 「平台 SHALL 支持为 MCP 工具添加命名空间前缀，避免与其他来源的工具重名」，
 * 且「调用时使用带前缀的名称」。
 * 本能力在注册时即使用带前缀的名字，注册名与调用名<b>必然一致</b>。
 *
 * <p><b>重名即拒绝</b>：spec 要求
 * 「同一智能体注册的全部工具 SHALL 名称唯一，重名时 SHALL 拒绝注册并指明冲突」。
 * 本能力在装配期检测冲突并抛出，消息含冲突工具名。
 *
 * <p><b>治理三件套真接上框架</b>：每次调用依次经过
 * <b>权限策略 → 速率限制 → 实际调用 → 审计记录</b>，
 * 全部在 {@link McpToolGateway} 内完成 —— 拒绝策略的工具<b>不被执行</b>。
 *
 * <p><b>逐工具策略的双口径</b>：{@code perToolPolicy} 与 {@code disabledTools}
 * 都按<b>原始工具名</b>或<b>带前缀的调用名</b>命中 ——
 * 用户看定义时通常只知道原始名，只认调用名会让配置形同虚设。
 * （更严重的是：策略不命中会回落默认策略，
 * 于是「本该拒绝」的工具会被<b>真实执行</b>。）
 *
 * <p><b>与 {@code permission} 能力的关系</b>：MCP 工具的权限判定在
 * <b>平台网关内</b>完成（{@link McpToolGateway}），
 * 不经框架权限引擎；但两者的<b>缺省语义必须一致</b> ——
 * {@code mcp.client.defaultPolicy} 未显式配置时<b>跟随</b>
 * {@code permission.defaultPolicy}（声明了 {@code permission} 能力时其缺省为 DENY）。
 * 否则两个体系缺省相反（MCP 放行、其余拒绝），用户无从察觉。
 * 详见 {@link #resolveDefaultPolicy(CapabilityContext)}。
 *
 * <p><b>未声明即不可用</b>：能力实现可能已注册但当前定义未声明它，
 * 此时所有入口抛 {@link IllegalStateException}。
 */
public final class McpClientCapability implements AgentCapability, ConfigKeyAwareCapability {

    /** 能力标识 —— 契约全表内的一项。 */
    public static final String CAPABILITY_ID = "mcp.client";

    /** 配置键：单次工具调用的超时（毫秒）。 */
    public static final String CONFIG_TIMEOUT_MILLIS = "timeoutMillis";

    /** 配置键：连接初始化握手超时（毫秒）。 */
    public static final String CONFIG_INITIALIZATION_TIMEOUT_MILLIS = "initializationTimeoutMillis";

    /** 配置键：传输方式。 */
    public static final String CONFIG_TRANSPORT = "transport";

    /** 配置键：外部服务器声明清单（集成声明 id 列表）。 */
    public static final String CONFIG_SERVERS = "servers";

    /** 配置键：默认命名空间前缀。 */
    public static final String CONFIG_NAMESPACE = "namespace";

    /** 配置键：被禁用的 MCP 工具清单（按服务器名或工具名）。 */
    public static final String CONFIG_DISABLED_TOOLS = "disabledTools";

    /** 配置键：逐工具权限策略。 */
    public static final String CONFIG_PER_TOOL_POLICY = "perToolPolicy";

    /**
     * 配置键：默认权限策略。
     *
     * <p><b>缺省时跟随 {@code permission} 能力的缺省策略</b> ——
     * 声明了 {@code permission} 能力（缺省 DENY）时，
     * MCP 工具同样默认拒绝；只有未声明 {@code permission} 能力时才缺省 ALLOW。
     * 显式配置本键则<b>优先</b>于 {@code permission} 的缺省。
     *
     * @see #resolveDefaultPolicy(CapabilityContext)
     */
    public static final String CONFIG_DEFAULT_POLICY = "defaultPolicy";

    /** 配置键：按工具限流上限（窗口内调用次数）。 */
    public static final String CONFIG_RATE_LIMIT = "rateLimit";

    /** 配置键：限流窗口时长（秒）。 */
    public static final String CONFIG_RATE_LIMIT_WINDOW_SECONDS = "rateLimitWindowSeconds";

    /** 配置键：非必需服务器连接失败时的处置策略。 */
    public static final String CONFIG_ON_SERVER_FAILURE = "onServerFailure";

    /**
     * 本能力生效的配置键集合 —— 与 schema 中 {@code mcp.client} 的键一一对应。
     *
     * <p>由 {@link ConfigKeyAwareCapability} 的守护契约消费。
     */
    public static final Set<String> EFFECTIVE_CONFIG_KEYS = Set.of(
            CONFIG_TIMEOUT_MILLIS,
            CONFIG_INITIALIZATION_TIMEOUT_MILLIS,
            CONFIG_TRANSPORT,
            CONFIG_SERVERS,
            CONFIG_NAMESPACE,
            CONFIG_DISABLED_TOOLS,
            CONFIG_PER_TOOL_POLICY,
            CONFIG_DEFAULT_POLICY,
            CONFIG_RATE_LIMIT,
            CONFIG_RATE_LIMIT_WINDOW_SECONDS,
            CONFIG_ON_SERVER_FAILURE);

    /** 处置策略：连接失败即阻断装配。 */
    public static final String ON_FAILURE_BLOCK = "BLOCK";

    /** 处置策略：连接失败时以其余服务器继续。 */
    public static final String ON_FAILURE_CONTINUE = "CONTINUE";

    /** 合法的处置策略取值集合。 */
    public static final Set<String> SUPPORTED_FAILURE_POLICIES =
            Set.of(ON_FAILURE_BLOCK, ON_FAILURE_CONTINUE);

    /**
     * 缺省的连接失败处置策略。
     *
     * <p><b>为什么缺省是 CONTINUE</b>：服务器声明里的 {@code required}
     * 已经表达了「这台服务器是不是必需」的<b>逐台</b>意图 ——
     * {@code required=false} 的服务器本就意味着「连不上可以继续」。
     * 若缺省是 BLOCK，{@code required=false} 就会名存实亡，
     * 「非必需服务器」这个概念也就没有意义了。
     * 需要「所有服务器都必须连上」时，显式配 {@code BLOCK}。
     */
    public static final String DEFAULT_ON_SERVER_FAILURE = ON_FAILURE_CONTINUE;

    /** 默认单次调用超时（毫秒）。 */
    public static final int DEFAULT_TIMEOUT_MILLIS = 30_000;

    /**
     * {@code permission} 能力的标识 —— MCP 工具的缺省策略在未显式配置时跟随它。
     *
     * @see #resolveDefaultPolicy(CapabilityContext)
     */
    public static final String PERMISSION_CAPABILITY_ID = "permission";

    /** {@code permission} 能力的缺省策略配置键。 */
    public static final String PERMISSION_CONFIG_DEFAULT_POLICY = "defaultPolicy";

    /**
     * {@code permission} 能力的缺省策略取值 —— 默认拒绝一切未显式允许的工具。
     */
    public static final String PERMISSION_DEFAULT_POLICY_DENY = "DENY";

    /** 默认初始化超时（毫秒）。 */
    public static final int DEFAULT_INITIALIZATION_TIMEOUT_MILLIS = 10_000;

    /** 默认限流窗口时长（秒）。 */
    public static final int DEFAULT_RATE_LIMIT_WINDOW_SECONDS = 60;

    /** 审计动作：服务器连接失败。 */
    public static final String AUDIT_CONNECT_FAILED = "mcp.connect.failed";

    /** 审计动作：工具被权限策略拒绝。 */
    public static final String AUDIT_PERMISSION_DENIED = "mcp.permission.denied";

    /** 审计动作：工具被限流拒绝。 */
    public static final String AUDIT_RATE_LIMITED = "mcp.rate_limited";

    /** MCP 客户端工厂 —— 部署侧提供传输实现。 */
    private final McpClientFactory clientFactory;

    /** 审计出口 —— 每次调用都经此留痕。 */
    private final McpAuditSink auditSink;

    /**
     * MCP 工具调用器注册表 —— 承载端口选中的调用器。
     *
     * <p><b>为什么需要它</b>：
     * {@code orchestration.mcp} 端口的实现（如真实调用器、降级兜底器）
     * 在端口层被解析出来，
     * 而能力侧需要一个<b>受控调用入口</b> ——
     * 工具调用必须经由权限策略 → 限流 → 调用 → 审计这条唯一通路，
     * 直接把端口实现塞进客户端工厂会绕过治理三件套。
     *
     * <p>可为空：只有接入端口绑定时才会有内容。
     */
    private final McpToolInvokerRegistry invokerRegistry;

    /** 本次装配是否声明并装配了本能力。 */
    private volatile boolean assembled;

    /** 本次装配已连接的服务器。 */
    private final Map<String, McpClient> connectedClients = new LinkedHashMap<>();

    /** 本次装配生效的工具清单（带前缀的调用名 → 描述）。 */
    private final Map<String, McpToolDescriptor> registeredTools = new LinkedHashMap<>();

    /** 本次装配的工具调用网关 —— 权限、限流与审计的统一入口。 */
    private volatile McpToolGateway gateway;

    /** 最近一次装配的上下文 —— 供运行期审计留痕。 */
    private volatile CapabilityContext currentContext;

    /**
     * 构造 MCP 客户端能力。
     *
     * @param clientFactory MCP 客户端工厂；不可为 {@code null}
     * @param auditSink     审计出口；不可为 {@code null}
     * @throws IllegalArgumentException 参数为 {@code null} 时抛出
     */
    public McpClientCapability(McpClientFactory clientFactory, McpAuditSink auditSink) {
        this(clientFactory, auditSink, null);
    }

    /**
     * 构造 MCP 客户端能力 —— 接入 MCP 工具调用器注册表。
     *
     * <p><b>为什么多了注册表</b>：
     * {@code orchestration.mcp} 端口的实现经绑定阶段登记在本注册表上，
     * 能力装配期从中取出实际生效的调用器。
     * 注册表为空表示未接入端口绑定 ——
     * 此时能力仍用自己构造的受控网关，行为与既有完全一致。
     *
     * @param clientFactory   MCP 客户端工厂；不可为 {@code null}
     * @param auditSink       审计出口；不可为 {@code null}
     * @param invokerRegistry MCP 工具调用器注册表；可为空
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public McpClientCapability(
            McpClientFactory clientFactory,
            McpAuditSink auditSink,
            McpToolInvokerRegistry invokerRegistry) {
        if (clientFactory == null) {
            throw new IllegalArgumentException("MCP 客户端工厂不能为空");
        }
        if (auditSink == null) {
            throw new IllegalArgumentException("MCP 审计出口不能为空");
        }
        this.clientFactory = clientFactory;
        this.auditSink = auditSink;
        this.invokerRegistry = invokerRegistry;
    }

    @Override
    public String id() {
        return CAPABILITY_ID;
    }

    @Override
    public Set<String> effectiveConfigKeys() {
        return EFFECTIVE_CONFIG_KEYS;
    }

    @Override
    public void onAssemblyStart() {
        // 装配周期重置：关闭上次装配留下的连接，清空工具清单。
        // 否则「本次未声明 MCP 能力」却仍有可用工具与连接残留。
        closeClients();
        registeredTools.clear();
        gateway = null;
        currentContext = null;
        assembled = false;
    }

    @Override
    public void validate(CapabilityContext context) {
        // 配置合法性在装配期全部检查完毕：非法配置不得产出可运行实例。
        Integer timeout = CapabilityConfigs.optionalIntValue(context, CAPABILITY_ID, CONFIG_TIMEOUT_MILLIS);
        if (timeout != null && timeout <= 0) {
            throw new IllegalArgumentException(
                    "能力 " + CAPABILITY_ID + " 的配置 " + CONFIG_TIMEOUT_MILLIS + " 必须为正整数");
        }
        Integer initializationTimeout = CapabilityConfigs.optionalIntValue(
                context, CAPABILITY_ID, CONFIG_INITIALIZATION_TIMEOUT_MILLIS);
        if (initializationTimeout != null && initializationTimeout <= 0) {
            throw new IllegalArgumentException(
                    "能力 " + CAPABILITY_ID + " 的配置 " + CONFIG_INITIALIZATION_TIMEOUT_MILLIS
                            + " 必须为正整数");
        }
        Integer rateLimit = CapabilityConfigs.optionalIntValue(context, CAPABILITY_ID, CONFIG_RATE_LIMIT);
        if (rateLimit != null && rateLimit <= 0) {
            throw new IllegalArgumentException(
                    "能力 " + CAPABILITY_ID + " 的配置 " + CONFIG_RATE_LIMIT + " 必须为正整数");
        }
        Integer window = CapabilityConfigs.optionalIntValue(
                context, CAPABILITY_ID, CONFIG_RATE_LIMIT_WINDOW_SECONDS);
        if (window != null && window <= 0) {
            throw new IllegalArgumentException(
                    "能力 " + CAPABILITY_ID + " 的配置 " + CONFIG_RATE_LIMIT_WINDOW_SECONDS
                            + " 必须为正整数");
        }
        String transport = CapabilityConfigs.stringValue(context, CAPABILITY_ID, CONFIG_TRANSPORT, "");
        if (!transport.isEmpty()) {
            // 传输方式取值必须在合法集合内，且实现侧必须支持该传输方式 ——
            // 否则装配期才发现「配了不存在的传输方式」。
            McpTransport parsed = McpTransport.parse(transport);
            if (!clientFactory.supportedTransports().contains(parsed)) {
                throw new IllegalArgumentException(
                        "能力 " + CAPABILITY_ID + " 的配置 " + CONFIG_TRANSPORT + " 指定的传输方式 "
                                + parsed + " 在当前环境不受支持，可用传输方式: "
                                + clientFactory.supportedTransports());
            }
        }
        String onFailure = CapabilityConfigs.stringValue(
                context, CAPABILITY_ID, CONFIG_ON_SERVER_FAILURE, DEFAULT_ON_SERVER_FAILURE);
        if (!SUPPORTED_FAILURE_POLICIES.contains(onFailure)) {
            throw new IllegalArgumentException(
                    "能力 " + CAPABILITY_ID + " 的配置 " + CONFIG_ON_SERVER_FAILURE + " 取值非法: "
                            + onFailure + "，合法取值: " + SUPPORTED_FAILURE_POLICIES);
        }
        // 逐工具策略的值域必须在装配期校验 —— 值域来源与 permission.perTool 同一套词汇。
        parsePerToolPolicy(context);
    }

    @Override
    public void apply(CapabilityContext context, AgentBuilder builder) {
        PlatformAgentBuilder platformBuilder = PlatformBuilders.requirePlatformBuilder(builder);

        List<McpServerSpec> servers = resolveServers(context);
        McpRateLimiter rateLimiter = resolveRateLimiter(context);
        Set<String> disabledTools = readDisabledTools(context);
        // 逐工具策略先按<b>用户写的字面名</b>解析（装配期校验值域），
        // 待工具清单拉齐后再做口径归一 —— 见 resolvePolicy 的说明。
        Map<String, PermissionPolicy> rawPerToolPolicy = parsePerToolPolicy(context);

        Map<String, McpToolDescriptor> selected = new LinkedHashMap<>();
        List<String> failures = new ArrayList<>();
        String onServerFailure = CapabilityConfigs.stringValue(
                context, CAPABILITY_ID, CONFIG_ON_SERVER_FAILURE, DEFAULT_ON_SERVER_FAILURE);

        for (McpServerSpec server : servers) {
            try {
                connectServer(server, context, disabledTools, selected);
            } catch (McpToolConflictException conflict) {
                // 工具名冲突不是连接失败 —— 它是<b>注册期</b>的冲突，
                // 不该被包装成连接失败（那会把「名字撞了」误报成「连不上」）。
                throw conflict;
            } catch (RuntimeException failure) {
                // 失败必定被记录 —— 不静默忽略。
                failures.add(server.name() + ": " + failure.getMessage());
                auditSink.record(new McpAuditRecord(
                        subjectOf(context),
                        "mcp.connect:" + server.name(),
                        "服务器 " + server.name() + "（" + server.transport() + "）",
                        McpCallStatus.ERROR,
                        Instant.now()));

                if (server.isRequired()) {
                    // 必需服务器连接失败 → 装配失败，指明是哪个服务器。
                    // 不静默降级：SHALL NOT 在缺少该服务器的情况下继续运行。
                    throw new McpConnectionException(
                            "MCP 服务器 " + server.name() + " 连接失败，装配中止: "
                                    + failure.getMessage(),
                            failure);
                }
                if (ON_FAILURE_BLOCK.equals(onServerFailure)) {
                    // 处置策略为 BLOCK 时，非必需服务器的失败同样阻断装配 ——
                    // 否则「BLOCK」只是一个不生效的装饰性配置键。
                    throw new McpConnectionException(
                            "MCP 服务器 " + server.name() + " 连接失败，装配中止（onServerFailure=BLOCK）: "
                                    + failure.getMessage(),
                            failure);
                }
                context.audit().record(AUDIT_CONNECT_FAILED,
                        "MCP 服务器 " + server.name() + " 连接失败，已记录并按配置继续: "
                                + failure.getMessage());
            }
        }

        // 重名检测：spec 要求「重名时 SHALL 拒绝注册并指明冲突」。
        // 与智能体自身声明的工具名也参与比对 —— 冲突同样是重名。
        rejectDuplicateToolNames(context, selected);

        // 逐工具策略的口径归一必须在工具清单拉齐<b>之后</b> ——
        // 只有此时才知道每个工具的原始名与调用名的对应关系。
        McpToolPolicy policy = resolvePolicy(context, rawPerToolPolicy, selected);

        // 本次装配生效的工具清单落到能力自身，供 availableTools() 观察。
        this.registeredTools.clear();
        this.registeredTools.putAll(selected);

        McpToolGateway toolGateway = new McpToolGateway(
                connectedClients, policy, rateLimiter, auditSink, subjectOf(context),
                resolvePortInvoker());
        selected.values().forEach(toolGateway::register);
        this.gateway = toolGateway;
        this.currentContext = context;

        platformBuilder.mcpTools(List.copyOf(selected.values()), toolGateway);
        this.assembled = true;
    }

    /**
     * 解析本次装配生效的<b>端口调用器</b>。
     *
     * <p><b>为什么端口调用器优先</b>：
     * 部署侧通过 {@code orchestration.mcp} 端口选定了调用实现时，
     * 那个实现才是实际生效的调用能力 ——
     * 否则「部署配置选了 MCP 调用实现」与「能力实际用自己连的客户端」
     * 会同时成立，配置写了却不生效。
     *
     * <p><b>未接入端口绑定时返回空</b>：
     * 调用经客户端发起，既有行为完全不变。
     *
     * @return 端口调用器；未接入端口绑定时返回空
     */
    private McpToolInvoker resolvePortInvoker() {
        if (invokerRegistry == null) {
            return null;
        }
        return invokerRegistry.deploymentDefault().orElse(null);
    }

    /**
     * 返回本次装配生效的 MCP 工具清单（带命名空间前缀的调用名）。
     *
     * <p><b>查询语义：未装配时返回空列表而非抛异常</b> ——
     * 装配失败后调用方需要看到「一个工具都没有」这个事实
     * （残留状态才是问题），而不是一个把它遮住的异常。
     * <b>动作语义</b>（{@link #invoke}）则在未装配时抛异常 ——
     * 未声明就不该产生任何 MCP 行为。
     *
     * @return 工具描述列表；未装配时返回空列表
     */
    public List<McpToolDescriptor> availableTools() {
        return List.copyOf(registeredTools.values());
    }

    /**
     * 调用一个 MCP 工具 —— 经权限、限流与审计的治理入口。
     *
     * <p><b>能力自身是入口</b>：调用方不绕到 {@link McpClient} 实现去测。
     *
     * @param qualifiedName 工具的调用名（带命名空间前缀）；不可为空白
     * @param arguments     调用参数；无参数时传空映射
     * @return 调用结果
     * @throws IllegalStateException 本能力未被装配时抛出
     * @throws McpRateLimiter.McpRateLimitExceededException 被限流拒绝时抛出
     */
    public McpToolResult invoke(String qualifiedName, Map<String, Object> arguments) {
        requireAssembled();
        return gateway.invoke(qualifiedName, arguments == null ? Map.of() : arguments);
    }

    /**
     * 返回 MCP 调用的审计记录，可按工具名与时间检索。
     *
     * @param toolName 工具调用名；为空表示不限工具
     * @param from     起始时间（含）；为 {@code null} 表示不限下界
     * @param to       结束时间（含）；为 {@code null} 表示不限上界
     * @return 审计记录列表（按时间升序）
     * @throws IllegalStateException 本能力未被装配时抛出
     */
    public List<McpAuditRecord> auditRecords(String toolName, Instant from, Instant to) {
        requireAssembled();
        return auditSink.query(toolName, from, to);
    }

    /**
     * 返回本次装配已连接的 MCP 服务器名称。
     *
     * <p><b>查询语义：未装配时返回空集合</b>（同 {@link #availableTools()}）——
     * 装配失败后调用方需要看到「一个都没连上」这个事实。
     *
     * @return 服务器名称集合；未装配时返回空集合
     */
    public Set<String> connectedServers() {
        return Set.copyOf(connectedClients.keySet());
    }

    /**
     * 返回本次装配生效的 MCP 工具权限策略。
     *
     * @return 权限策略；未装配时返回 {@code null}
     * @throws IllegalStateException 本能力未被装配时抛出
     */
    public McpToolPolicy toolPolicy() {
        requireAssembled();
        return gateway.policy();
    }

    /**
     * 返回本次装配生效的 MCP 工具限流器。
     *
     * @return 限流器；未装配时返回 {@code null}
     * @throws IllegalStateException 本能力未被装配时抛出
     */
    public McpRateLimiter rateLimiter() {
        requireAssembled();
        return gateway.rateLimiter();
    }

    /**
     * 连接一个 MCP 服务器并筛选其工具。
     *
     * @param server        服务器声明
     * @param context       能力执行上下文
     * @param disabledTools 被禁用的工具名集合
     * @param selected      已选中的工具（累加）
     * @throws McpToolConflictException 工具名与已选中的工具重名时抛出
     */
    private void connectServer(
            McpServerSpec server,
            CapabilityContext context,
            Set<String> disabledTools,
            Map<String, McpToolDescriptor> selected) {
        McpClient client = clientFactory.create(server);
        try {
            client.connect(server);
        } catch (McpClient.McpClientException failure) {
            closeQuietly(client);
            throw failure;
        }
        connectedClients.put(server.name(), client);

        for (McpToolDescriptor descriptor : client.listTools()) {
            // 被禁用的工具不注册 —— 但同服务器的其余工具照常注册。
            if (isDisabled(descriptor, disabledTools)) {
                continue;
            }
            // 重名检测必须在<b>累加时</b>做：若等到最后用 Map 比对，
            // 先到的同名工具已被后来的覆盖，重名就查不出来了 ——
            // 「重名 SHALL 拒绝注册」会变成一句空话。
            McpToolDescriptor existing = selected.get(descriptor.qualifiedName());
            if (existing != null) {
                throw new McpToolConflictException(
                        "MCP 工具名冲突: " + descriptor.qualifiedName()
                                + "（来自服务器 " + existing.serverName() + " 与 "
                                + descriptor.serverName() + "），重名工具拒绝注册");
            }
            selected.put(descriptor.qualifiedName(), descriptor);
        }
    }

    /**
     * 判断工具是否被禁用清单命中。
     *
     * <p><b>两种命中口径</b>：按<b>调用名</b>（带前缀）或按<b>原始工具名</b>。
     * 用户看定义时通常只知道原始工具名 —— 只认调用名会让禁用清单形同虚设。
     *
     * @param descriptor    工具描述
     * @param disabledTools 禁用清单
     * @return 被禁用返回 {@code true}
     */
    private static boolean isDisabled(McpToolDescriptor descriptor, Set<String> disabledTools) {
        if (disabledTools.isEmpty()) {
            return false;
        }
        return disabledTools.contains(descriptor.qualifiedName())
                || disabledTools.contains(descriptor.name());
    }

    /**
     * 检测工具重名并拒绝 —— 消息指明冲突的工具名。
     *
     * @param context 能力执行上下文
     * @param selected 已选中的工具
     */
    private void rejectDuplicateToolNames(
            CapabilityContext context, Map<String, McpToolDescriptor> selected) {
        Set<String> declaredToolNames = new LinkedHashSet<>();
        context.spec().tools().forEach(toolSpec -> {
            if (toolSpec != null && toolSpec.id() != null) {
                declaredToolNames.add(toolSpec.id());
            }
        });

        Set<String> seen = new LinkedHashSet<>();
        for (McpToolDescriptor descriptor : selected.values()) {
            String qualifiedName = descriptor.qualifiedName();
            if (!seen.add(qualifiedName)) {
                throw new McpToolConflictException(
                        "MCP 工具名冲突: " + qualifiedName + "（来自服务器 " + descriptor.serverName()
                                + "），重名工具拒绝注册");
            }
            if (declaredToolNames.contains(qualifiedName)) {
                throw new McpToolConflictException(
                        "MCP 工具名冲突: " + qualifiedName + " 与智能体自身声明的工具重名，拒绝注册");
            }
        }
    }

    /**
     * 解析本次装配要连接的服务器声明。
     *
     * <p>服务器声明来自智能体定义的<b>集成声明段落</b>（{@code type} 为 {@code mcp}），
     * 其取舍由 {@code servers} 配置键决定。
     *
     * @param context 能力执行上下文
     * @return 服务器声明列表
     */
    private List<McpServerSpec> resolveServers(CapabilityContext context) {
        List<String> selected = readStringList(context, CONFIG_SERVERS);
        List<McpServerSpec> servers = new ArrayList<>();
        String defaultNamespace = CapabilityConfigs.stringValue(
                context, CAPABILITY_ID, CONFIG_NAMESPACE, McpServerSpec.DEFAULT_NAMESPACE);
        String defaultTransport = CapabilityConfigs.stringValue(
                context, CAPABILITY_ID, CONFIG_TRANSPORT, "");
        Long timeout = CapabilityConfigs.optionalIntValue(context, CAPABILITY_ID, CONFIG_TIMEOUT_MILLIS) == null
                ? null
                : CapabilityConfigs.optionalIntValue(context, CAPABILITY_ID, CONFIG_TIMEOUT_MILLIS).longValue();
        Long initializationTimeout =
                CapabilityConfigs.optionalIntValue(
                        context, CAPABILITY_ID, CONFIG_INITIALIZATION_TIMEOUT_MILLIS) == null
                        ? null
                        : CapabilityConfigs.optionalIntValue(
                                context, CAPABILITY_ID, CONFIG_INITIALIZATION_TIMEOUT_MILLIS).longValue();

        for (io.github.itaudio.agentplatform.spec.IntegrationSpec integration : context.spec().integrations()) {
            if (integration == null || !"mcp".equalsIgnoreCase(integration.type())) {
                continue;
            }
            if (!integration.enabled()) {
                continue;
            }
            // servers 配置为「全选」时启用全部集成；配置了清单时只启用清单内的集成。
            if (!selected.isEmpty() && !selected.contains(integration.id())) {
                continue;
            }
            Map<String, Object> config = integration.config();
            String transport = stringFrom(config, "transport", defaultTransport);
            McpTransport parsedTransport = transport.isEmpty()
                    ? McpTransport.STREAMABLE_HTTP
                    : McpTransport.parse(transport);
            String namespace = stringFrom(config, "namespace", defaultNamespace);
            boolean required = booleanFrom(config, "required", true);
            servers.add(new McpServerSpec(
                    integration.id(),
                    integration.endpoint(),
                    parsedTransport,
                    required,
                    namespace,
                    stringMapFrom(config, "env"),
                    stringMapFrom(config, "headers"),
                    timeout,
                    initializationTimeout));
        }
        return List.copyOf(servers);
    }

    /**
     * 解析本次装配生效的工具权限策略。
     *
     * <p><b>逐工具策略必须做口径归一</b>（本方法的全部要点）：
     * 用户在 {@code perToolPolicy} 里写的工具名，可能写的是
     * <b>原始工具名</b>（如 {@code search}），也可能写的是
     * <b>带命名空间前缀的调用名</b>（如 {@code ns_search}）——
     * 用户看智能体定义时通常只知道原始名。
     * 若只按调用名查表，原始名写法的策略<b>不命中</b>，
     * 回落默认策略后被拒绝的工具会被<b>真实执行</b> ——
     * 这是安全缺陷，不是体验问题。
     *
     * <p>因此归一规则是：<b>两个名字都登记</b> ——
     * 原始名命中时同步映射到该工具的调用名，调用名直接登记。
     * 这与 {@code disabledTools} 的双口径实现是<b>同一个能力内的同一口径</b>，
     * 不允许两个键各认各的。
     *
     * <p><b>冲突时的优先级</b>：用户<b>显式写下的调用名</b>优先于
     * 「由原始名派生出的调用名条目」——
     * 调用名指向具体服务器上的具体工具，辨识度更高、写法更具体。
     * 该优先级与配置 Map 的迭代顺序<b>无关</b>，
     * 否则同一份配置会随机地时而拒绝时而放行。
     *
     * @param context          能力执行上下文
     * @param rawPerToolPolicy 用户字面写的逐工具策略
     * @param selected         本次装配选中的工具（原始名与调用名的映射来源）
     * @return 权限策略
     */
    private McpToolPolicy resolvePolicy(
            CapabilityContext context,
            Map<String, PermissionPolicy> rawPerToolPolicy,
            Map<String, McpToolDescriptor> selected) {
        PermissionPolicy defaultPolicy = resolveDefaultPolicy(context);

        // 分两步归一，<b>顺序不可颠倒</b>：
        // 第一步登记用户<b>字面写下的</b>名字（调用名写法与原始名写法都先占位）；
        // 第二步才把原始名映射到调用名。
        // 若把两步混在一次遍历里，「原始名写法」派生出的调用名条目会覆盖
        // 用户<b>显式写下的</b>调用名条目 —— 而 Map.of(...) 的迭代顺序不保证，
        // 结果就变成随机的安全缺陷（同一份配置有时拒绝有时放行）。
        Map<String, PermissionPolicy> normalized = new LinkedHashMap<>();
        for (Map.Entry<String, PermissionPolicy> entry : rawPerToolPolicy.entrySet()) {
            normalized.put(entry.getKey(), entry.getValue());
        }
        // 第二步：原始名写法 → 同步映射到该工具的调用名。
        // 用 putIfAbsent 语义：<b>用户显式写下的调用名优先</b>，
        // 它是更具体、更有辨识度的写法（ns_search 明确指向某一个服务器的工具）。
        for (Map.Entry<String, PermissionPolicy> entry : rawPerToolPolicy.entrySet()) {
            String writtenName = entry.getKey();
            for (McpToolDescriptor descriptor : selected.values()) {
                if (descriptor.name().equals(writtenName)) {
                    normalized.putIfAbsent(descriptor.qualifiedName(), entry.getValue());
                }
            }
        }
        return new McpToolPolicy(defaultPolicy, normalized);
    }

    /**
     * 解析本次装配生效的<b>默认</b>权限策略。
     *
     * <p><b>缺省时跟随 {@code permission} 能力的缺省策略</b>：
     * 用户声明了 {@code permission} 能力（其缺省是 {@code DENY} ——
     * 「默认拒绝一切未显式允许的工具」）并同时声明 {@code mcp.client} 时，
     * MCP 工具<b>也</b>必须是默认拒绝的。
     *
     * <p><b>为什么必须跟随</b>（复审 Important-3）：
     * 若 {@code mcp.client} 缺省 {@code ALLOW} 而 {@code permission} 缺省 {@code DENY}，
     * 两个体系的缺省语义<b>相反</b> ——
     * 用户以为「未显式允许的工具一律拒绝」，MCP 工具却默认放行，
     * 且这种差异<b>不报错、不告警</b>，用户无从察觉。
     * 「配一处即可管控全部工具」是权限体系最基本的直觉，不能被悄悄破坏。
     *
     * <p><b>优先级</b>：
     * <ol>
     *   <li>{@code mcp.client.defaultPolicy} 显式配置 → 用它（用户显式表态，最高优先）；</li>
     *   <li>否则声明了 {@code permission} 能力 → 跟随它的 {@code defaultPolicy}
     *       （未配置时为 {@code DENY}）；</li>
     *   <li>否则（未声明 {@code permission} 能力）→ 缺省 {@code ALLOW}
     *       （此时不存在「统一权限体系」的预期，缺省放行是合理的）。</li>
     * </ol>
     *
     * <p><b>实现方式</b>：直接读 {@code context.spec()} 里 {@code permission}
     * 能力的配置 —— <b>不依赖能力装配顺序</b>，
     * 因此 {@code mcp.client} 与 {@code permission} 谁先 apply 都不影响结果。
     *
     * @param context 能力执行上下文
     * @return 默认权限策略
     */
    private PermissionPolicy resolveDefaultPolicy(CapabilityContext context) {
        Object explicit = CapabilityConfigs.of(context, CAPABILITY_ID).get(CONFIG_DEFAULT_POLICY);
        if (explicit != null) {
            return parsePolicy(String.valueOf(explicit), CONFIG_DEFAULT_POLICY);
        }
        String permissionDefault = readPermissionDefaultPolicy(context);
        if (permissionDefault == null) {
            // 未声明 permission 能力 —— 没有统一的权限体系预期，缺省放行。
            return PermissionPolicy.ALLOW;
        }
        return parsePolicy(permissionDefault, PERMISSION_CAPABILITY_ID + "." + PERMISSION_CONFIG_DEFAULT_POLICY);
    }

    /**
     * 读取 {@code permission} 能力的缺省策略取值。
     *
     * @param context 能力执行上下文
     * @return 缺省策略取值；未声明 {@code permission} 能力时返回 {@code null}
     */
    private static String readPermissionDefaultPolicy(CapabilityContext context) {
        for (CapabilitySpec capabilitySpec : context.spec().capabilities()) {
            if (capabilitySpec == null
                    || !PERMISSION_CAPABILITY_ID.equals(capabilitySpec.id())) {
                continue;
            }
            Map<String, Object> config = capabilitySpec.config();
            Object configured = config == null
                    ? null
                    : config.get(PERMISSION_CONFIG_DEFAULT_POLICY);
            return configured == null
                    ? PERMISSION_DEFAULT_POLICY_DENY
                    : String.valueOf(configured);
        }
        return null;
    }

    /**
     * 解析逐工具权限策略。
     *
     * @param context 能力执行上下文
     * @return 工具调用名 → 权限策略
     */
    private Map<String, PermissionPolicy> parsePerToolPolicy(CapabilityContext context) {
        Object raw = CapabilityConfigs.of(context, CAPABILITY_ID).get(CONFIG_PER_TOOL_POLICY);
        if (raw == null) {
            return Map.of();
        }
        if (!(raw instanceof Map<?, ?> rawMap)) {
            throw new IllegalArgumentException(
                    "能力 " + CAPABILITY_ID + " 的配置 " + CONFIG_PER_TOOL_POLICY
                            + " 必须为「工具名 → 策略」的映射");
        }
        Map<String, PermissionPolicy> perTool = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : rawMap.entrySet()) {
            String toolName = entry.getKey() == null ? null : String.valueOf(entry.getKey()).trim();
            if (toolName == null || toolName.isEmpty()) {
                throw new IllegalArgumentException(
                        "能力 " + CAPABILITY_ID + " 的配置 " + CONFIG_PER_TOOL_POLICY + " 含空工具名");
            }
            Object policyValue = entry.getValue();
            if (policyValue == null) {
                throw new IllegalArgumentException(
                        "能力 " + CAPABILITY_ID + " 的配置 " + CONFIG_PER_TOOL_POLICY
                                + " 中工具 " + toolName + " 的策略不能为空");
            }
            perTool.put(toolName, parsePolicy(String.valueOf(policyValue), toolName));
        }
        return Map.copyOf(perTool);
    }

    /**
     * 把配置中的策略取值解析为平台侧策略。
     *
     * <p>取值词汇与 {@code permission} 能力完全一致 ——
     * {@code ALLOW} / {@code DENY} / {@code REQUIRE_APPROVAL}。
     *
     * @param raw    原始取值
     * @param source 出处（用于错误信息）
     * @return 平台侧策略
     */
    private static PermissionPolicy parsePolicy(String raw, String source) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException(
                    "能力 " + CAPABILITY_ID + " 的权限策略取值不能为空（来源: " + source + "）");
        }
        return switch (raw.trim().toUpperCase(java.util.Locale.ROOT)) {
            case "ALLOW" -> PermissionPolicy.ALLOW;
            case "DENY" -> PermissionPolicy.DENY;
            case "REQUIRE_APPROVAL" -> PermissionPolicy.REQUIRE_APPROVAL;
            default -> throw new IllegalArgumentException(
                    "能力 " + CAPABILITY_ID + " 的权限策略取值非法: " + raw + "（来源: " + source
                            + "），合法取值: ALLOW / DENY / REQUIRE_APPROVAL");
        };
    }

    /**
     * 解析本次装配生效的限流器。
     *
     * @param context 能力执行上下文
     * @return 限流器
     */
    private McpRateLimiter resolveRateLimiter(CapabilityContext context) {
        Integer limit = CapabilityConfigs.optionalIntValue(context, CAPABILITY_ID, CONFIG_RATE_LIMIT);
        if (limit == null) {
            // 未配置限流 → 不限流（上限为 Integer.MAX_VALUE）。
            return new io.github.itaudio.agentplatform.spi.mcp.SlidingWindowMcpRateLimiter(0);
        }
        int windowSeconds = CapabilityConfigs.intValue(
                context, CAPABILITY_ID, CONFIG_RATE_LIMIT_WINDOW_SECONDS,
                DEFAULT_RATE_LIMIT_WINDOW_SECONDS);
        return new io.github.itaudio.agentplatform.spi.mcp.SlidingWindowMcpRateLimiter(
                limit, java.time.Duration.ofSeconds(windowSeconds), java.time.Clock.systemUTC());
    }

    /**
     * 读取被禁用的工具清单。
     *
     * @param context 能力执行上下文
     * @return 禁用清单
     */
    private Set<String> readDisabledTools(CapabilityContext context) {
        return new LinkedHashSet<>(readStringList(context, CONFIG_DISABLED_TOOLS));
    }

    /**
     * 读取一个字符串列表配置项。
     *
     * @param context    能力执行上下文
     * @param key        配置键
     * @return 字符串列表；未配置时返回空列表
     */
    private static List<String> readStringList(CapabilityContext context, String key) {
        Object raw = CapabilityConfigs.of(context, CAPABILITY_ID).get(key);
        if (!(raw instanceof List<?> rawList)) {
            return List.of();
        }
        List<String> values = new ArrayList<>();
        for (Object value : rawList) {
            if (value == null) {
                continue;
            }
            String text = String.valueOf(value).trim();
            if (!text.isEmpty() && !values.contains(text)) {
                values.add(text);
            }
        }
        return List.copyOf(values);
    }

    /**
     * 从集成配置中读取字符串值。
     *
     * @param config       集成配置
     * @param key          配置键
     * @param defaultValue 缺省值
     * @return 字符串值
     */
    private static String stringFrom(Map<String, Object> config, String key, String defaultValue) {
        Object value = config.get(key);
        if (value == null) {
            return defaultValue == null ? "" : defaultValue;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() && defaultValue != null ? defaultValue : text;
    }

    /**
     * 从集成配置中读取布尔值。
     *
     * @param config       集成配置
     * @param key          配置键
     * @param defaultValue 缺省值
     * @return 布尔值
     */
    private static boolean booleanFrom(Map<String, Object> config, String key, boolean defaultValue) {
        Object value = config.get(key);
        if (value == null) {
            return defaultValue;
        }
        if (value instanceof Boolean bool) {
            return bool;
        }
        String text = String.valueOf(value).trim();
        if ("true".equalsIgnoreCase(text)) {
            return true;
        }
        if ("false".equalsIgnoreCase(text)) {
            return false;
        }
        return defaultValue;
    }

    /**
     * 从集成配置中读取字符串映射。
     *
     * @param config 集成配置
     * @param key    配置键
     * @return 字符串映射；未配置时返回空映射
     */
    private static Map<String, String> stringMapFrom(Map<String, Object> config, String key) {
        Object raw = config.get(key);
        if (!(raw instanceof Map<?, ?> rawMap)) {
            return Map.of();
        }
        Map<String, String> values = new LinkedHashMap<>();
        rawMap.forEach((mapKey, mapValue) -> {
            if (mapKey != null && mapValue != null) {
                values.put(String.valueOf(mapKey), String.valueOf(mapValue));
            }
        });
        return Map.copyOf(values);
    }

    /**
     * 返回审计记录中的调用主体。
     *
     * @param context 能力执行上下文
     * @return 调用主体
     */
    private static String subjectOf(CapabilityContext context) {
        String tenantId = context.tenantId();
        if (tenantId == null || tenantId.isBlank()) {
            return "unknown";
        }
        return tenantId;
    }

    /**
     * 关闭全部已连接的客户端。
     */
    private void closeClients() {
        connectedClients.forEach((name, client) -> closeQuietly(client));
        connectedClients.clear();
    }

    /**
     * 安静地关闭一个客户端 —— 关闭失败不影响主流程。
     *
     * @param client 客户端
     */
    private static void closeQuietly(McpClient client) {
        try {
            client.close();
        } catch (RuntimeException ignored) {
            // 关闭失败不改变主流程结论；连接资源由客户端自身负责回收。
        }
    }

    /**
     * 断言本能力已被装配。
     *
     * @throws IllegalStateException 本能力未被装配时抛出
     */
    private void requireAssembled() {
        if (!assembled) {
            throw new IllegalStateException(
                    "能力 " + CAPABILITY_ID + " 未被装配：当前定义未声明该能力，不得产生任何 MCP 行为");
        }
    }

    /**
     * 返回本能力是否已被装配。
     *
     * @return 已装配返回 {@code true}
     */
    public boolean assembled() {
        return assembled;
    }
}
