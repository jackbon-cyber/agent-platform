package io.github.itaudio.agentplatform.spi.config;

import io.github.itaudio.agentplatform.spi.mcp.McpServerToolDefinition;
import io.github.itaudio.agentplatform.spi.mcp.McpToolDescriptor;
import io.github.itaudio.agentplatform.spi.port.CapabilityAware;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * MCP 注册中心端口 —— 企业级 MCP 架构的控制面边界（Nacos MCP Registry 的平台侧契约）。
 *
 * <p><b>为什么单独设端口而不复用 {@link AiRegistryPort}</b>：
 * {@code AiRegistryPort} 管理的是服务实例（注册/心跳/发现），键为「服务名+实例标识」；
 * 本端口管理的是 MCP 服务定义（服务器 + 工具清单 + 参数 Schema + 版本），
 * 键为「服务器名+版本」。两者是「运行时寻址」与「AI 能力目录」两种不同的事实，
 * 塞进同一接口会让注销实例与下线工具混为一谈（沿用 ADR 既有分工原则）。
 *
 * <p><b>零技术栈</b>：签名与返回值只用 JDK 类型与平台 MCP 类型，
 * 禁止出现 Nacos 客户端类型。Nacos 只能以 HTTP OpenAPI 形态出现在 adapter 层
 * （见 ADR-0006：Enforcer 禁止 {@code com.alibaba.nacos:*} 进入平台依赖面）。
 *
 * <p><b>幂等</b>：同一 {@code (serverName, version)} 重复注册 SHALL 更新而非报错；
 * 注销不存在的服务器 SHALL 不抛异常 —— 与实例注册表同一口径。
 */
public interface McpRegistryPort extends CapabilityAware {

    /** 端口标识。 */
    String PORT_ID = "config.mcp-registry";

    /** 能力维度键 —— 是否为降级实现（取值 "true"/"false"）。 */
    String DEGRADED = PortCapability.DEGRADED;

    /**
     * 返回本实现的标识。
     *
     * @return 实现标识；不可为空白
     */
    String id();

    /**
     * 注册（或更新）一个 MCP 服务器定义。
     *
     * @param registration 注册请求；不可为 {@code null}，工具参数 Schema 必须合法
     * @return 注册后的服务器描述；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法或 Schema 非法时抛出
     * @throws McpRegistryException 注册失败时抛出（错误须可定位）
     */
    RegisteredMcpServer registerServer(McpServerRegistration registration);

    /**
     * 注销一个 MCP 服务器版本（幂等）。
     *
     * @param serverName 服务器名；不可为空白
     * @param version    版本号；不可为空白
     * @throws IllegalArgumentException 参数非法时抛出
     * @throws McpRegistryException 注销失败时抛出
     */
    void deregisterServer(String serverName, String version);

    /**
     * 按「服务器名+版本」查找已注册定义。
     *
     * @param serverName 服务器名；不可为空白
     * @param version    版本号；不可为空白
     * @return 服务器描述；不存在时返回空
     * @throws IllegalArgumentException 参数非法时抛出
     * @throws McpRegistryException 查询失败时抛出
     */
    Optional<RegisteredMcpServer> findServer(String serverName, String version);

    /**
     * 列出全部已注册的 MCP 服务器定义（按服务器名、版本升序）。
     *
     * @return 服务器描述列表；无注册时返回空列表
     * @throws McpRegistryException 查询失败时抛出
     */
    List<RegisteredMcpServer> listServers();

    /**
     * 发现全部已注册工具（目录视图，相当于 MCP tools/list 的注册侧来源）。
     *
     * <p>调用名 = 命名空间前缀 + 工具原名，与 {@link McpToolDescriptor#qualifiedName()} 同口径。
     *
     * @return 工具描述列表；无工具时返回空列表
     * @throws McpRegistryException 发现失败时抛出
     */
    List<McpToolDescriptor> discoverTools();

    /**
     * 返回本实现声明的能力维度。
     *
     * @return 能力维度；不可为 {@code null}
     */
    PortCapability capability();

    /** MCP 注册中心失败异常（零技术栈，只携带字符串）。 */
    class McpRegistryException extends RuntimeException {

        /**
         * 以消息构造。
         *
         * @param message 错误消息；须可定位
         */
        public McpRegistryException(String message) {
            super(message);
        }

        /**
         * 以消息与原因构造。
         *
         * @param message 错误消息；须可定位
         * @param cause   原因
         */
        public McpRegistryException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /**
     * MCP 服务器注册请求。
     *
     * @param serverName  服务器名；不可为空白
     * @param description 服务器描述；可为空串
     * @param endpoint    MCP 端点地址（Higress 暴露的 MCP 入口）；不可为空白
     * @param version     服务版本；不可为空白
     * @param namespace   工具命名空间前缀；缺省为空串（不加前缀）
     * @param tools       工具定义清单；不可为 {@code null}，每个工具的 parameters
     *                    必须是 {@code type=object} 且含 {@code properties} 映射的 JSON Schema
     * @param metadata    附加元数据；缺省时视为空映射
     */
    record McpServerRegistration(
            String serverName,
            String description,
            String endpoint,
            String version,
            String namespace,
            List<McpServerToolDefinition> tools,
            Map<String, String> metadata) {

        /**
         * 规范化构造：校验必填字段、校验每个工具的 Schema 形态、冻结集。
         *
         * @throws IllegalArgumentException 任一必填字段非法或 Schema 非法时抛出
         */
        public McpServerRegistration {
            if (serverName == null || serverName.isBlank()) {
                throw new IllegalArgumentException("MCP 服务器名不能为空");
            }
            if (endpoint == null || endpoint.isBlank()) {
                throw new IllegalArgumentException("MCP 服务端点不能为空");
            }
            if (version == null || version.isBlank()) {
                throw new IllegalArgumentException("MCP 服务版本不能为空");
            }
            if (tools == null) {
                throw new IllegalArgumentException("MCP 工具清单不能为空");
            }
            serverName = serverName.trim();
            description = description == null ? "" : description.trim();
            endpoint = endpoint.trim();
            version = version.trim();
            namespace = namespace == null ? "" : namespace.trim();
            for (McpServerToolDefinition tool : tools) {
                validateToolSchema(tool);
            }
            tools = List.copyOf(tools);
            metadata = metadata == null ? Map.of() : Map.copyOf(metadata);
        }

        /**
         * 校验单个工具的参数 Schema 是否为合法的对象型 JSON Schema。
         *
         * <p><b>为什么在契约层校验而不是推给注册中心</b>：Schema 非法意味着 Agent 会拿着
         * 错误的参数定义去组织调用，错误要等执行期才暴露；契约层拒绝可使失败前移，
         * 且两侧（平台/注册中心）对「合法」只有一个口径。
         *
         * @param tool 工具定义；不可为 {@code null}
         * @throws IllegalArgumentException 工具为空或 Schema 非法时抛出
         */
        static void validateToolSchema(McpServerToolDefinition tool) {
            if (tool == null) {
                throw new IllegalArgumentException("MCP 工具定义不能为空");
            }
            Object type = tool.parameters().get(McpServerToolDefinition.TYPE_SCHEMA_KEY);
            Object properties = tool.parameters().get(McpServerToolDefinition.PROPERTIES_SCHEMA_KEY);
            if (!"object".equals(type) || !(properties instanceof Map<?, ?>)) {
                throw new IllegalArgumentException("MCP 工具 " + tool.name()
                        + " 的参数定义非法：必须为 type=object 且含 properties 映射的 JSON Schema");
            }
        }
    }

    /**
     * 已注册的 MCP 服务器描述。
     *
     * @param serverName  服务器名
     * @param description 服务器描述
     * @param endpoint    MCP 端点地址
     * @param version     服务版本
     * @param namespace   工具命名空间前缀
     * @param tools       工具定义清单
     * @param metadata    附加元数据
     * @param registeredAt 首次注册时刻；不可为 {@code null}
     * @param updatedAt    最近更新时刻；不可为 {@code null}
     */
    record RegisteredMcpServer(
            String serverName,
            String description,
            String endpoint,
            String version,
            String namespace,
            List<McpServerToolDefinition> tools,
            Map<String, String> metadata,
            Instant registeredAt,
            Instant updatedAt) {

        /**
         * 规范化构造：校验必填字段并冻结集。
         *
         * @throws IllegalArgumentException 必填字段非法或时刻为空时抛出
         */
        public RegisteredMcpServer {
            if (serverName == null || serverName.isBlank()) {
                throw new IllegalArgumentException("MCP 服务器名不能为空");
            }
            if (endpoint == null || endpoint.isBlank()) {
                throw new IllegalArgumentException("MCP 服务端点不能为空");
            }
            if (version == null || version.isBlank()) {
                throw new IllegalArgumentException("MCP 服务版本不能为空");
            }
            if (tools == null) {
                throw new IllegalArgumentException("MCP 工具清单不能为空");
            }
            if (registeredAt == null || updatedAt == null) {
                throw new IllegalArgumentException("MCP 服务器注册时刻不能为空");
            }
            serverName = serverName.trim();
            description = description == null ? "" : description.trim();
            endpoint = endpoint.trim();
            version = version.trim();
            namespace = namespace == null ? "" : namespace.trim();
            tools = List.copyOf(tools);
            metadata = metadata == null ? Map.of() : Map.copyOf(metadata);
        }

        /**
         * 把本服务器的工具展开为目录描述（调用名带命名空间前缀）。
         *
         * @return 工具描述列表
         */
        public List<McpToolDescriptor> toolDescriptors() {
            List<McpToolDescriptor> descriptors = new ArrayList<>(tools.size());
            for (McpServerToolDefinition tool : tools) {
                String qualifiedName = namespace.isEmpty() ? tool.name() : namespace + tool.name();
                descriptors.add(new McpToolDescriptor(
                        tool.name(), tool.name(), tool.description(), qualifiedName, serverName));
            }
            return List.copyOf(descriptors);
        }
    }
}
