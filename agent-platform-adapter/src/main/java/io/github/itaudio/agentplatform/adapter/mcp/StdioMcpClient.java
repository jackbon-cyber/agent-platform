package io.github.itaudio.agentplatform.adapter.mcp;

import io.github.itaudio.agentplatform.spi.mcp.McpClient;
import io.github.itaudio.agentplatform.spi.mcp.McpServerSpec;
import io.github.itaudio.agentplatform.spi.mcp.McpToolDescriptor;
import io.github.itaudio.agentplatform.spi.mcp.McpToolResult;
import io.github.itaudio.agentplatform.spi.mcp.McpTransport;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 基于标准输入输出的 MCP 客户端实现 —— 平台以子进程方式启动 MCP 服务器。
 *
 * <p><b>第二种传输方式</b>：spec 要求「平台 SHALL 支持至少两种传输方式」。
 * 本实现与 {@link HttpMcpClient} 一起覆盖了两种：
 * HTTP 形态（{@link McpTransport#STREAMABLE_HTTP} / {@link McpTransport#SSE}）
 * 与进程内形态（{@link McpTransport#STDIO}）。
 *
 * <p><b>不引入 MCP Java SDK</b>：子进程经 JDK 的 {@link ProcessBuilder} 启动，
 * 协议消息按 MCP 的「行分隔 JSON-RPC」形态读写 —— 无需任何第三方依赖。
 *
 * <p><b>命令来自声明</b>：{@link McpServerSpec#endpoint()} 在 STDIO 形态下
 * 是<b>启动命令</b>（含参数，以空格分隔）；
 * 环境变量来自 {@link McpServerSpec#environment()}。
 *
 * <p><b>超时真生效</b>（R-T5-5）：子进程的 {@code stdout} 读取是阻塞的 ——
 * 服务器不回应时 {@code readLine()} 会永久阻塞，装配线程随之挂死。
 * 因此每一次响应读取都经 {@link ExecutorService} + {@link Future#get(long, TimeUnit)}
 * 加了硬超时：超时后<b>强制终止子进程</b>并抛
 * {@link McpClientException}（消息含服务器名与超时值）。
 * 初始化阶段用 {@link McpServerSpec#initializationTimeoutMillis()}，
 * 其余阶段用 {@link McpServerSpec#timeoutMillis()}。
 *
 * <p><b>资源回收</b>：{@link #close()} 终止子进程并关闭流 ——
 * 装配失败回滚时调用它，避免留下孤儿进程。
 */
public final class StdioMcpClient implements McpClient {

    /** 缺省超时毫秒数 —— 声明未给超时时的兜底。 */
    public static final long DEFAULT_TIMEOUT_MILLIS = 30_000L;

    /** 服务器名称。 */
    private final String serverName;

    /** JSON 编解码器。 */
    private final McpJsonCodec codec;

    /** 请求标识自增器。 */
    private final AtomicLong requestIds = new AtomicLong();

    /** 子进程；未启动时为 {@code null}。 */
    private volatile Process process;

    /** 进程标准输入的写入端。 */
    private volatile Writer inputWriter;

    /** 进程标准输出的读取端。 */
    private volatile BufferedReader outputReader;

    /** 已连接标志。 */
    private volatile boolean connected;

    /** 已缓存的工具清单。 */
    private volatile List<McpToolDescriptor> cachedTools = List.of();

    /** 当前服务器声明。 */
    private volatile McpServerSpec spec;

    /**
     * 响应读取的执行器 —— 把阻塞的 {@code readLine()} 挪到独立线程，
     * 使主线程可以带着硬超时等待它。
     *
     * <p><b>单线程即可</b>：同一时刻只会有一次响应读取在进行。
     */
    private final ExecutorService readerExecutor;

    /**
     * 以默认编解码器创建。
     *
     * @param serverName 服务器名称；不可为空白
     */
    public StdioMcpClient(String serverName) {
        this(serverName, new JacksonMcpJsonCodec());
    }

    /**
     * 以指定编解码器创建。
     *
     * @param serverName 服务器名称；不可为空白
     * @param codec      JSON 编解码器；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public StdioMcpClient(String serverName, McpJsonCodec codec) {
        if (serverName == null || serverName.isBlank()) {
            throw new IllegalArgumentException("MCP 服务器名称不能为空");
        }
        if (codec == null) {
            throw new IllegalArgumentException("MCP JSON 编解码器不能为空");
        }
        this.serverName = serverName;
        this.codec = codec;
        this.readerExecutor = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "mcp-stdio-reader-" + serverName);
            thread.setDaemon(true);
            return thread;
        });
    }

    @Override
    public String serverName() {
        return serverName;
    }

    @Override
    public void connect(McpServerSpec spec) {
        if (spec == null) {
            throw new IllegalArgumentException("MCP 服务器声明不能为空");
        }
        if (spec.transport() != McpTransport.STDIO) {
            throw new McpClientException(
                    "MCP 服务器 " + spec.name() + " 声明的传输方式是 " + spec.transport()
                            + "，不适用于标准输入输出客户端");
        }
        this.spec = spec;
        try {
            ProcessBuilder processBuilder = new ProcessBuilder(parseCommand(spec.endpoint()));
            processBuilder.environment().putAll(spec.environment());
            Process started = processBuilder.start();
            this.process = started;
            this.inputWriter = new OutputStreamWriter(
                    started.getOutputStream(), StandardCharsets.UTF_8);
            this.outputReader = new BufferedReader(
                    new InputStreamReader(started.getInputStream(), StandardCharsets.UTF_8));

            Map<String, Object> initializeParams = new LinkedHashMap<>();
            initializeParams.put("protocolVersion", "2025-06-18");
            initializeParams.put("capabilities", Map.of());
            initializeParams.put("clientInfo", Map.of("name", "agent-platform", "version", "0.1.0"));
            // 初始化阶段用 initializationTimeoutMillis —— 服务器不回应时，
            // 装配线程不会永久挂死（见 readResponse 的超时实现）。
            request("initialize", initializeParams, initializationTimeoutOf(spec));
            notify("notifications/initialized");

            this.connected = true;
            this.cachedTools = fetchTools();
        } catch (RuntimeException failure) {
            close();
            throw new McpClientException(
                    "MCP 服务器 " + spec.name() + " 连接失败（STDIO，启动命令 "
                            + spec.endpoint() + "）: " + failure.getMessage(),
                    failure);
        } catch (IOException exception) {
            close();
            throw new McpClientException(
                    "MCP 服务器 " + spec.name() + " 连接失败（STDIO，启动命令 "
                            + spec.endpoint() + "）: " + exception.getMessage(),
                    exception);
        }
    }

    @Override
    public List<McpToolDescriptor> listTools() {
        requireConnected();
        return cachedTools;
    }

    @Override
    public McpToolResult invoke(String qualifiedName, Map<String, Object> arguments) {
        requireConnected();
        McpServerSpec currentSpec = spec;
        String originalName = stripNamespace(qualifiedName, currentSpec);
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("name", originalName);
        params.put("arguments", arguments == null ? Map.of() : arguments);

        Map<String, Object> decoded = codec.decodeToolResult(request("tools/call", params));
        Object text = decoded.get("text");
        Object isError = decoded.get("isError");
        return new McpToolResult(
                text == null ? "" : String.valueOf(text),
                Boolean.TRUE.equals(isError),
                serverName);
    }

    @Override
    public void close() {
        connected = false;
        cachedTools = List.of();
        closeQuietly(inputWriter);
        closeQuietly(outputReader);
        Process current = process;
        process = null;
        if (current != null) {
            current.destroy();
        }
        // 读线程是守护线程，但显式关闭可让它立刻退出，
        // 不留下一条挂着的线程。
        readerExecutor.shutdownNow();
    }

    /**
     * 拉取并缓存工具清单。
     *
     * @return 工具描述列表
     */
    private List<McpToolDescriptor> fetchTools() {
        List<Map<String, Object>> rawTools = codec.decodeTools(request("tools/list", Map.of()));
        McpServerSpec currentSpec = spec;
        List<McpToolDescriptor> descriptors = new ArrayList<>(rawTools.size());
        for (Map<String, Object> rawTool : rawTools) {
            Object rawName = rawTool.get("name");
            if (rawName == null) {
                continue;
            }
            String toolName = String.valueOf(rawName).trim();
            if (toolName.isEmpty()) {
                continue;
            }
            Object rawDescription = rawTool.get("description");
            descriptors.add(new McpToolDescriptor(
                    currentSpec.name() + "/" + toolName,
                    toolName,
                    rawDescription == null ? "" : String.valueOf(rawDescription),
                    qualify(currentSpec, toolName),
                    currentSpec.name()));
        }
        return List.copyOf(descriptors);
    }

    /**
     * 发送一条 JSON-RPC <b>通知</b> —— 无 id、无响应。
     *
     * <p>通知与请求的区别是协议要求：通知不期待响应，
     * 服务端也不应回消息 —— 若服务端回了，客户端的响应队列会错位
     * （下一次 {@code tools/list} 会读到上一条通知的响应）。
     *
     * @param method 方法名
     */
    private void notify(String method) {
        writeLine(codec.encodeNotification(method, Map.of()));
    }

    /**
     * 写出一行 JSON-RPC 消息。
     *
     * @param body 消息体
     */
    private void writeLine(String body) {
        Writer writer = inputWriter;
        if (writer == null) {
            throw new McpClientException("MCP 服务器 " + serverName + " 的标准输入尚未就绪");
        }
        try {
            writer.write(body);
            writer.write("\n");
            writer.flush();
        } catch (IOException exception) {
            throw new McpClientException(
                    "MCP 服务器 " + serverName + " 的标准输入写入失败: " + exception.getMessage(),
                    exception);
        }
    }

    /**
     * 写出一条 JSON-RPC 请求并读取其响应。
     *
     * @param method 方法名
     * @param params 方法参数
     * @return 响应体
     */
    private String request(String method, Map<String, Object> params) {
        return request(method, params, timeoutOf(spec));
    }

    /**
     * 写出一条 JSON-RPC 请求并<b>带硬超时</b>地读取其响应。
     *
     * <p><b>为什么必须有超时</b>：子进程的 {@code stdout} 读取是阻塞的 ——
     * 服务器不回应（或僵死）时 {@code readLine()} 会永久阻塞，
     * 装配线程随之挂死，整个装配流程被拖住。
     * 超时后<b>强制终止子进程</b>并抛出带服务器名与超时值的异常，
     * 让失败「可定位」而非「无声卡住」。
     *
     * @param method      方法名
     * @param params      方法参数
     * @param timeoutMillis 超时毫秒数；必须为正数
     * @return 响应体
     */
    private String request(String method, Map<String, Object> params, long timeoutMillis) {
        writeLine(codec.encodeRequest(requestIds.incrementAndGet(), method, params));
        return readResponse(timeoutMillis, method);
    }

    /**
     * 带硬超时地读取一条 JSON-RPC 响应。
     *
     * @param timeoutMillis 超时毫秒数；必须为正数
     * @param method        正在等待的方法名（用于错误信息定位）
     * @return 响应体
     */
    private String readResponse(long timeoutMillis, String method) {
        BufferedReader reader = outputReader;
        if (reader == null) {
            throw new McpClientException("MCP 服务器 " + serverName + " 的标准输出尚未就绪");
        }
        Future<String> pending = readerExecutor.submit(() -> {
            String line;
            while ((line = reader.readLine()) != null) {
                String trimmed = line.strip();
                if (!trimmed.isEmpty()) {
                    return trimmed;
                }
            }
            throw new McpClientException(
                    "MCP 服务器 " + serverName + " 的标准输出已结束，未收到响应");
        });
        try {
            return pending.get(timeoutMillis, TimeUnit.MILLISECONDS);
        } catch (TimeoutException timeout) {
            pending.cancel(true);
            // 超时即视为服务器失联 —— 强制终止子进程，
            // 否则那个不响应的进程会一直挂在系统里。
            destroyProcessForcibly();
            throw new McpClientException(
                    "MCP 服务器 " + serverName + " 在 " + timeoutMillis + " 毫秒内未响应（等待 "
                            + method + "），已终止其子进程；请检查服务器状态或调大超时配置",
                    timeout);
        } catch (InterruptedException interrupted) {
            pending.cancel(true);
            Thread.currentThread().interrupt();
            throw new McpClientException(
                    "MCP 服务器 " + serverName + " 的响应读取被中断（等待 " + method + "）",
                    interrupted);
        } catch (ExecutionException failure) {
            Throwable cause = failure.getCause() == null ? failure : failure.getCause();
            if (cause instanceof McpClientException clientException) {
                throw clientException;
            }
            throw new McpClientException(
                    "MCP 服务器 " + serverName + " 的标准输出读取失败（等待 " + method + "）: "
                            + cause.getMessage(),
                    cause);
        }
    }

    /**
     * 返回该声明的初始化超时毫秒数。
     *
     * @param currentSpec 服务器声明
     * @return 初始化超时毫秒数
     */
    private static long initializationTimeoutOf(McpServerSpec currentSpec) {
        Long configured = currentSpec.initializationTimeoutMillis();
        return configured == null ? DEFAULT_TIMEOUT_MILLIS : configured;
    }

    /**
     * 返回该声明的单次调用超时毫秒数。
     *
     * @param currentSpec 服务器声明
     * @return 超时毫秒数
     */
    private static long timeoutOf(McpServerSpec currentSpec) {
        if (currentSpec == null) {
            return DEFAULT_TIMEOUT_MILLIS;
        }
        Long configured = currentSpec.timeoutMillis();
        return configured == null ? DEFAULT_TIMEOUT_MILLIS : configured;
    }

    /**
     * 返回子进程当前是否仍在运行。
     *
     * <p><b>包级可见</b>：供同包测试观察「超时后子进程确已被终止」——
     * 孤儿进程会一直占着系统资源，这是超时路径必须守住的事实。
     *
     * @return 子进程存活返回 {@code true}
     */
    boolean isChildProcessAlive() {
        Process current = process;
        return current != null && current.isAlive();
    }

    /**
     * 强制终止子进程 —— 超时路径专用。
     */
    private void destroyProcessForcibly() {
        Process current = process;
        if (current != null) {
            current.destroyForcibly();
        }
    }

    /**
     * 把启动命令拆分为命令与参数。
     *
     * <p><b>为什么必须支持引号</b>：
     * 启动命令通常由配置拼装而成，而可执行文件路径<b>可能含空格</b>
     * （Windows 的 {@code C:\Program Files\...}、Linux 的 {@code /opt/my apps/...}）。
     * 配置侧按 shell 惯例用引号把这类路径括起来，
     * 若这里只按空白切分，引号会残留在参数里 ——
     * 进程启动时把 {@code "C:\Program"} 当成可执行文件，报「No such file or directory」。
     * <b>这类失败只在路径含空格时出现</b>，
     * 因此在没有空格的路径上（多数 Linux 环境）测试全绿，
     * 缺陷要到真实用户环境才暴露。
     *
     * <p><b>支持的语义</b>：双引号与单引号均可包裹路径；
     * 引号内的空白不切分；引号可与无引号片段拼接
     * （如 {@code --flag="a b"} → {@code --flag=a b}）。
     *
     * @param commandLine 启动命令
     * @return 命令与参数列表
     * @throws IllegalArgumentException 命令为空时抛出
     */
    private static List<String> parseCommand(String commandLine) {
        if (commandLine == null || commandLine.isBlank()) {
            throw new IllegalArgumentException("STDIO 传输的启动命令不能为空");
        }
        List<String> parts = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean inQuotes = false;
        char quoteChar = 0;
        boolean hasToken = false;
        for (int index = 0; index < commandLine.length(); index++) {
            char character = commandLine.charAt(index);
            if (inQuotes) {
                if (character == quoteChar) {
                    inQuotes = false;
                } else {
                    current.append(character);
                }
                continue;
            }
            if (character == '"' || character == '\'') {
                // 引号内的内容属于同一个 token —— 即使引号内为空，也要保留 token 本身
                inQuotes = true;
                quoteChar = character;
                hasToken = true;
                continue;
            }
            if (Character.isWhitespace(character)) {
                if (hasToken) {
                    parts.add(current.toString());
                    current.setLength(0);
                    hasToken = false;
                }
                continue;
            }
            current.append(character);
            hasToken = true;
        }
        if (hasToken) {
            parts.add(current.toString());
        }
        if (parts.isEmpty()) {
            throw new IllegalArgumentException("STDIO 传输的启动命令不能为空");
        }
        return parts;
    }

    /**
     * 计算工具的调用名 —— 命名空间前缀 + 原始工具名。
     *
     * @param currentSpec 服务器声明
     * @param toolName    原始工具名
     * @return 调用名
     */
    private static String qualify(McpServerSpec currentSpec, String toolName) {
        String namespace = currentSpec.namespace();
        if (namespace == null || namespace.isEmpty()) {
            return toolName;
        }
        return namespace + "_" + toolName;
    }

    /**
     * 去掉调用名中的命名空间前缀，还原服务器侧的原始工具名。
     *
     * @param qualifiedName 调用名
     * @param currentSpec   服务器声明
     * @return 原始工具名
     */
    private static String stripNamespace(String qualifiedName, McpServerSpec currentSpec) {
        String namespace = currentSpec.namespace();
        if (namespace == null || namespace.isEmpty()) {
            return qualifiedName;
        }
        String prefix = namespace + "_";
        if (qualifiedName.startsWith(prefix)) {
            return qualifiedName.substring(prefix.length());
        }
        return qualifiedName;
    }

    /**
     * 安静地关闭一个流 —— 关闭失败不影响主流程。
     *
     * @param closeable 待关闭对象；可为 {@code null}
     */
    private static void closeQuietly(AutoCloseable closeable) {
        if (closeable == null) {
            return;
        }
        try {
            closeable.close();
        } catch (Exception ignored) {
            // 关闭失败不改变主流程结论。
        }
    }

    /**
     * 断言已连接。
     *
     * @throws McpClientException 未连接时抛出
     */
    private void requireConnected() {
        if (!connected) {
            throw new McpClientException("MCP 服务器 " + serverName + " 尚未连接");
        }
    }
}
