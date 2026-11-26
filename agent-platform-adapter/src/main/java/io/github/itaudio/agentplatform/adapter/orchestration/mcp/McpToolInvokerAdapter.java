package io.github.itaudio.agentplatform.adapter.orchestration.mcp;

import io.github.itaudio.agentplatform.spec.PortImplementationIds;
import io.github.itaudio.agentplatform.spi.mcp.McpClient;
import io.github.itaudio.agentplatform.spi.mcp.McpServerSpec;
import io.github.itaudio.agentplatform.spi.mcp.McpToolDescriptor;
import io.github.itaudio.agentplatform.spi.mcp.McpToolResult;
import io.github.itaudio.agentplatform.spi.orchestration.McpArgumentValidation;
import io.github.itaudio.agentplatform.spi.orchestration.McpToolInvokerPort;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * MCP 工具调用器 —— 第 9 层的<b>生产实现</b>。
 *
 * <p><b>它不是「测试替身」</b>：通过 MCP 协议调用外部工具是真实的生产形态，
 * 它与「平台内建工具」是同一端口下的两种实现，而不是「真/假」之分。
 *
 * <p><b>与既有 {@code McpToolGateway}（core 层）的分工</b>：
 * 网关负责<b>受控调用语义</b>（权限 → 限流 → 调用 → 审计），
 * 它是 core 层的装配产物；
 * 本类负责<b>调用能力本身</b>（连服务器、发现工具、参数校验、超时、结果归一）。
 * 本类<b>不重复实现</b>权限与限流 ——
 * 那正是任务 3.6.3「收敛既有语义，不重复定义第二套会话契约」的要求。
 *
 * <p><b>为什么参数校验在调用之前</b>：
 * MCP 服务器对参数校验通常很宽松（约定优于校验），
 * 不在平台侧校验，错误就只能在执行到一半时才暴露。
 *
 * <p><b>超时是真的超时</b>：调用跑在独立线程上，
 * 超时后中断调用线程并返回失败结果 ——
 * 只返回失败而让请求继续跑，等于资源泄漏。
 *
 * <p><b>零第三方依赖</b>：只用 JDK 类型与平台契约类型。
 */
public final class McpToolInvokerAdapter implements McpToolInvokerPort {

    /** 实现标识。 */
    public static final String IMPLEMENTATION_ID = PortImplementationIds.ORCHESTRATION_MCP_INVOKER;

    /** 端口标识。 */
    public static final String PORT_ID = McpToolInvokerPort.PORT_ID;

    /** 调用线程池的核心线程数。 */
    public static final int CORE_POOL_SIZE = 4;

    /** 调用线程池的最大线程数。 */
    public static final int MAXIMUM_POOL_SIZE = 16;

    /** 调用线程池的等待队列容量 —— 有界，避免调用堆积吃满内存。 */
    public static final int QUEUE_CAPACITY = 64;

    /** MCP 客户端工厂 —— 按传输方式产出客户端。 */
    private final io.github.itaudio.agentplatform.spi.mcp.McpClientFactory clientFactory;

    /** 服务器声明 → 客户端。 */
    private final Map<String, McpClient> clients = new LinkedHashMap<>();

    /** 服务器声明 → 该服务器的工具描述。 */
    private final Map<String, List<McpToolDescriptor>> toolsByServer = new LinkedHashMap<>();

    /** 工具调用名 → 必填参数名。 */
    private final Map<String, List<String>> requiredArguments = new LinkedHashMap<>();

    /** 调用线程池。 */
    private final ThreadPoolExecutor executor;

    /**
     * 以客户端工厂创建。
     *
     * @param clientFactory MCP 客户端工厂；不可为 {@code null}
     * @throws IllegalArgumentException 客户端工厂为 {@code null} 时抛出
     */
    public McpToolInvokerAdapter(
            io.github.itaudio.agentplatform.spi.mcp.McpClientFactory clientFactory) {
        if (clientFactory == null) {
            throw new IllegalArgumentException("MCP 客户端工厂不能为空");
        }
        this.clientFactory = clientFactory;
        this.executor = new ThreadPoolExecutor(
                CORE_POOL_SIZE,
                MAXIMUM_POOL_SIZE,
                0L,
                TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(QUEUE_CAPACITY),
                new McpCallThreadFactory(),
                new ThreadPoolExecutor.AbortPolicy());
    }

    @Override
    public String id() {
        return IMPLEMENTATION_ID;
    }

    /**
     * 连接一个 MCP 服务器并发现其工具。
     *
     * <p><b>为什么连接与发现放在一起</b>：
     * 工具清单是<b>连接之后</b>才有的事实 ——
     * 未连接就无从发现。分开写会让调用方以为可以先发现后连接。
     *
     * @param spec 服务器声明；不可为 {@code null}
     * @throws McpToolInvokerException 连接或发现失败时抛出（错误须可定位）
     */
    public void connect(McpServerSpec spec) {
        if (spec == null) {
            throw new IllegalArgumentException("MCP 服务器声明不能为空");
        }
        McpClient client = clientFactory.create(spec);
        try {
            client.connect(spec);
        } catch (RuntimeException failure) {
            throw new McpToolInvokerException(
                    "MCP 服务器 " + spec.name() + " 连接失败: " + failure.getMessage(),
                    failure);
        }
        clients.put(spec.name(), client);
        try {
            toolsByServer.put(spec.name(), List.copyOf(client.listTools()));
        } catch (RuntimeException failure) {
            throw new McpToolInvokerException(
                    "MCP 服务器 " + spec.name() + " 的工具发现失败: " + failure.getMessage(),
                    failure);
        }
    }

    /**
     * 登记一个工具的必填参数名 —— 供参数校验使用。
     *
     * @param qualifiedName      工具调用名；不可为空白
     * @param requiredParameters 必填参数名清单；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public void registerRequiredArguments(
            String qualifiedName, List<String> requiredParameters) {
        if (qualifiedName == null || qualifiedName.isBlank()) {
            throw new IllegalArgumentException("MCP 工具调用名不能为空");
        }
        if (requiredParameters == null) {
            throw new IllegalArgumentException("MCP 工具必填参数清单不能为空");
        }
        requiredArguments.put(qualifiedName.trim(), List.copyOf(requiredParameters));
    }

    @Override
    public List<McpToolDescriptor> discoverTools() {
        List<McpToolDescriptor> discovered = new java.util.ArrayList<>();
        toolsByServer.values().forEach(discovered::addAll);
        return List.copyOf(discovered);
    }

    @Override
    public List<McpToolDescriptor> tools() {
        return discoverTools();
    }

    @Override
    public McpArgumentValidation validateArguments(
            String qualifiedName, Map<String, Object> arguments) {
        if (qualifiedName == null || qualifiedName.isBlank()) {
            throw new IllegalArgumentException("MCP 工具调用名不能为空");
        }
        String normalizedName = qualifiedName.trim();
        List<String> required = requiredArguments.get(normalizedName);
        if (required == null || required.isEmpty()) {
            return McpArgumentValidation.accepted(normalizedName);
        }
        Map<String, Object> provided = arguments == null ? Map.of() : arguments;
        List<String> missing = required.stream()
                .filter(name -> !provided.containsKey(name))
                .toList();
        if (missing.isEmpty()) {
            return McpArgumentValidation.accepted(normalizedName);
        }
        return McpArgumentValidation.rejected(normalizedName, missing, List.of());
    }

    @Override
    public McpToolResult invoke(String qualifiedName, Map<String, Object> arguments) {
        return invoke(qualifiedName, arguments, Duration.ofSeconds(30));
    }

    @Override
    public McpToolResult invoke(
            String qualifiedName, Map<String, Object> arguments, Duration timeout) {
        if (qualifiedName == null || qualifiedName.isBlank()) {
            throw new IllegalArgumentException("MCP 工具调用名不能为空");
        }
        if (timeout == null) {
            throw new IllegalArgumentException("MCP 工具调用超时不能为空");
        }
        String normalizedName = qualifiedName.trim();
        McpArgumentValidation validation = validateArguments(normalizedName, arguments);
        if (!validation.accepted()) {
            throw new McpToolInvokerException(
                    "MCP 工具 " + normalizedName + " 的参数校验未通过，缺少: "
                            + validation.missingArguments());
        }
        McpClient client = locateClient(normalizedName);
        Map<String, Object> argumentsOrEmpty = arguments == null ? Map.of() : arguments;

        FutureTask<McpToolResult> task = new FutureTask<>(
                () -> client.invoke(normalizedName, argumentsOrEmpty));
        executor.execute(task);
        try {
            return task.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException expired) {
            task.cancel(true);
            return McpToolResult.failure(
                    "MCP 工具 " + normalizedName + " 的调用超时（" + timeout + "）",
                    serverOf(normalizedName));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            task.cancel(true);
            throw new McpToolInvokerException(
                    "等待 MCP 工具 " + normalizedName + " 调用完成时被中断",
                    interrupted);
        } catch (ExecutionException failure) {
            Throwable cause = failure.getCause() == null ? failure : failure.getCause();
            throw new McpToolInvokerException(
                    "MCP 工具 " + normalizedName + " 调用失败: " + cause.getMessage(),
                    cause);
        }
    }

    @Override
    public PortCapability capability() {
        return new PortCapability(Map.of(
                DEGRADED, "false",
                SUPPORTS_TIMEOUT, "true"));
    }

    /**
     * 关闭调用器 —— 断开所有连接并释放线程池。
     */
    public void close() {
        clients.values().forEach(client -> {
            try {
                client.close();
            } catch (RuntimeException ignored) {
                // 关闭失败不应阻止其余资源释放 ——
                // 逐个吞掉是此处唯一合适的处置。
            }
        });
        clients.clear();
        toolsByServer.clear();
        executor.shutdownNow();
    }

    /**
     * 定位工具所属的客户端。
     *
     * @param qualifiedName 工具调用名
     * @return 客户端
     * @throws McpToolInvokerException 工具未注册或服务器未连接时抛出
     */
    private McpClient locateClient(String qualifiedName) {
        String serverName = serverOf(qualifiedName);
        McpClient client = clients.get(serverName);
        if (client == null) {
            throw new McpToolInvokerException(
                    "MCP 工具 " + qualifiedName + " 所属的服务器 " + serverName + " 未连接");
        }
        return client;
    }

    /**
     * 返回该工具所属的 MCP 服务器名称。
     *
     * @param qualifiedName 工具调用名
     * @return 服务器名称；未知工具返回空串
     */
    private String serverOf(String qualifiedName) {
        for (Map.Entry<String, List<McpToolDescriptor>> entry : toolsByServer.entrySet()) {
            for (McpToolDescriptor descriptor : entry.getValue()) {
                if (descriptor.qualifiedName().equals(qualifiedName)) {
                    return entry.getKey();
                }
            }
        }
        return "";
    }

    /**
     * MCP 调用线程工厂 —— 给线程起可诊断的名字。
     */
    private static final class McpCallThreadFactory implements ThreadFactory {

        /** 线程序号。 */
        private final AtomicInteger threadSequence = new AtomicInteger();

        @Override
        public Thread newThread(Runnable runnable) {
            Thread thread = new Thread(
                    runnable, "mcp-call-" + threadSequence.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        }
    }
}
