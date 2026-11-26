package io.github.itaudio.agentplatform.core.capability.mcp;

import io.github.itaudio.agentplatform.core.capability.tracing.CredentialRedactor;
import io.github.itaudio.agentplatform.spi.capability.PermissionPolicy;
import io.github.itaudio.agentplatform.spi.mcp.McpAuditRecord;
import io.github.itaudio.agentplatform.spi.mcp.McpAuditSink;
import io.github.itaudio.agentplatform.spi.mcp.McpCallStatus;
import io.github.itaudio.agentplatform.spi.mcp.McpClient;
import io.github.itaudio.agentplatform.spi.mcp.McpRateLimiter;
import io.github.itaudio.agentplatform.spi.mcp.McpToolDescriptor;
import io.github.itaudio.agentplatform.spi.mcp.McpToolInvoker;
import io.github.itaudio.agentplatform.spi.mcp.McpToolPolicy;
import io.github.itaudio.agentplatform.spi.mcp.McpToolResult;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * MCP 工具调用网关 —— 权限策略、速率限制与调用审计的统一入口。
 *
 * <p><b>为什么三条约束必须收敛到一处</b>：spec 要求 MCP 工具的每次调用
 * 都受权限策略、限流与审计三条约束。若三者各走各的入口，
 * 就会出现「走了审计但没走限流」的旁路 —— 约束退化成约定而非事实。
 * 本类是<b>唯一</b>的调用路径：{@link #invoke(String, Map)} 内依次执行
 * <b>权限 → 限流 → 调用 → 审计</b>。
 *
 * <p><b>拒绝的工具 SHALL NOT 被执行</b>：权限判定在<b>触碰 MCP 服务器之前</b>完成 ——
 * 被拒绝时根本不会发出调用请求。
 *
 * <p><b>限流错误可区分</b>：超限时抛 {@link McpRateLimiter.McpRateLimitExceededException}
 * —— 与权限拒绝（返回失败结果）在类型与审计状态上都可区分。
 *
 * <p><b>失败也要留痕</b>：不论在哪一步失败，审计记录都被写入 ——
 * 被拒绝的调用若不记审计，「谁被拒了、为什么」就无从追溯。
 *
 * <p><b>零技术栈</b>：只用 JDK 类型与平台契约类型。
 */
public final class McpToolGateway implements McpToolInvoker {

    /** 服务器名称 → 客户端。 */
    private final Map<String, McpClient> clients;

    /** 工具权限策略。 */
    private final McpToolPolicy policy;

    /** 速率限制器。 */
    private final McpRateLimiter rateLimiter;

    /** 审计出口。 */
    private final McpAuditSink auditSink;

    /** 调用主体。 */
    private final String subject;

    /**
     * 端口选中的工具调用器 —— 实际调用经由它发起。
     *
     * <p><b>为什么可为空</b>：
     * 未接入端口绑定时，调用直接经由客户端发起 ——
     * 既有行为完全不变。
     */
    private final McpToolInvoker delegate;

    /** 工具调用名 → 描述。 */
    private final Map<String, McpToolDescriptor> descriptors = new LinkedHashMap<>();

    /**
     * 构造调用网关。
     *
     * @param clients    服务器名称 → 客户端；不可为 {@code null}
     * @param policy     工具权限策略；不可为 {@code null}
     * @param rateLimiter 速率限制器；不可为 {@code null}
     * @param auditSink  审计出口；不可为 {@code null}
     * @param subject    调用主体；不可为空白
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public McpToolGateway(
            Map<String, McpClient> clients,
            McpToolPolicy policy,
            McpRateLimiter rateLimiter,
            McpAuditSink auditSink,
            String subject) {
        if (clients == null) {
            throw new IllegalArgumentException("MCP 客户端集合不能为空");
        }
        if (policy == null) {
            throw new IllegalArgumentException("MCP 工具权限策略不能为空");
        }
        if (rateLimiter == null) {
            throw new IllegalArgumentException("MCP 速率限制器不能为空");
        }
        if (auditSink == null) {
            throw new IllegalArgumentException("MCP 审计出口不能为空");
        }
        if (subject == null || subject.isBlank()) {
            throw new IllegalArgumentException("MCP 调用主体不能为空");
        }
        this.clients = Map.copyOf(clients);
        this.policy = policy;
        this.rateLimiter = rateLimiter;
        this.auditSink = auditSink;
        this.subject = subject;
        this.delegate = null;
    }

    /**
     * 构造调用网关 —— 实际调用委派给端口选中的调用器。
     *
     * <p><b>为什么网关不自己发请求</b>：
     * 端口实现（{@code McpToolInvokerAdapter}）负责调用能力本身
     * （连服务器、参数校验、超时、结果归一），
     * 网关负责受控调用语义（权限 → 限流 → 调用 → 审计）。
     * 两者分工明确：治理链路留在平台侧，调用能力可插拔。
     *
     * <p><b>为什么仍然保留客户端集合</b>：
     * 端口实现未接入时，调用经客户端发起 ——
     * 两条通路的治理顺序完全一致。
     *
     * @param clients    服务器名称 → 客户端；不可为 {@code null}
     * @param policy     工具权限策略；不可为 {@code null}
     * @param rateLimiter 速率限制器；不可为 {@code null}
     * @param auditSink  审计出口；不可为 {@code null}
     * @param subject    调用主体；不可为空白
     * @param delegate   端口选中的调用器；为 {@code null} 时经客户端调用
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public McpToolGateway(
            Map<String, McpClient> clients,
            McpToolPolicy policy,
            McpRateLimiter rateLimiter,
            McpAuditSink auditSink,
            String subject,
            McpToolInvoker delegate) {
        if (clients == null) {
            throw new IllegalArgumentException("MCP 客户端集合不能为空");
        }
        if (policy == null) {
            throw new IllegalArgumentException("MCP 工具权限策略不能为空");
        }
        if (rateLimiter == null) {
            throw new IllegalArgumentException("MCP 速率限制器不能为空");
        }
        if (auditSink == null) {
            throw new IllegalArgumentException("MCP 审计出口不能为空");
        }
        if (subject == null || subject.isBlank()) {
            throw new IllegalArgumentException("MCP 调用主体不能为空");
        }
        this.clients = Map.copyOf(clients);
        this.policy = policy;
        this.rateLimiter = rateLimiter;
        this.auditSink = auditSink;
        this.subject = subject;
        this.delegate = delegate;
    }

    /**
     * 登记一个工具描述 —— 供 {@link #tools()} 观察与调用时定位服务器。
     *
     * @param descriptor 工具描述；不可为 {@code null}
     */
    public void register(McpToolDescriptor descriptor) {
        if (descriptor == null) {
            throw new IllegalArgumentException("MCP 工具描述不能为空");
        }
        descriptors.put(descriptor.qualifiedName(), descriptor);
    }

    @Override
    public McpToolResult invoke(String qualifiedName, Map<String, Object> arguments) {
        if (qualifiedName == null || qualifiedName.isBlank()) {
            throw new IllegalArgumentException("MCP 工具调用名不能为空");
        }
        Map<String, Object> argumentsOrEmpty = arguments == null ? Map.of() : arguments;
        String summary = summarize(argumentsOrEmpty);

        // ① 权限判定 —— 被拒绝的工具 SHALL NOT 被执行。
        PermissionPolicy effectivePolicy = policy.policyFor(qualifiedName);
        if (effectivePolicy == PermissionPolicy.DENY) {
            auditSink.record(new McpAuditRecord(
                    subject, qualifiedName, summary, McpCallStatus.PERMISSION_DENIED, Instant.now()));
            return McpToolResult.failure(
                    "工具 " + qualifiedName + " 被平台权限策略拒绝（DENY），未执行", serverOf(qualifiedName));
        }
        if (effectivePolicy == PermissionPolicy.REQUIRE_APPROVAL) {
            // 需人工审批的调用同样不执行 —— 审批未完成时不得触碰服务器。
            auditSink.record(new McpAuditRecord(
                    subject, qualifiedName, summary, McpCallStatus.PERMISSION_DENIED, Instant.now()));
            return McpToolResult.failure(
                    "工具 " + qualifiedName + " 需要人工审批（REQUIRE_APPROVAL），未执行",
                    serverOf(qualifiedName));
        }

        // ② 速率限制 —— 超限 SHALL 被拒绝并返回可区分的限流错误。
        if (!rateLimiter.tryAcquire(qualifiedName)) {
            auditSink.record(new McpAuditRecord(
                    subject, qualifiedName, summary, McpCallStatus.RATE_LIMITED, Instant.now()));
            throw new McpRateLimiter.McpRateLimitExceededException(
                    "工具 " + qualifiedName + " 的调用超过速率限制（上限 "
                            + rateLimiter.limit() + " 次/窗口），调用被拒绝");
        }

        // ③ 实际调用。
        //    端口选中的调用器在场时由它发起 —— 调用能力可插拔；
        //    不在场时经客户端发起 —— 既有行为不变。
        //    两条通路的治理顺序完全一致（权限 → 限流 → 调用 → 审计）。
        try {
            McpToolResult result = delegate != null
                    ? delegate.invoke(qualifiedName, argumentsOrEmpty)
                    : clientFor(qualifiedName).invoke(qualifiedName, argumentsOrEmpty);
            McpCallStatus status = result.isError() ? McpCallStatus.TOOL_FAILED : McpCallStatus.SUCCESS;
            auditSink.record(new McpAuditRecord(
                    subject, qualifiedName, summary, status, Instant.now()));
            return result;
        } catch (RuntimeException failure) {
            auditSink.record(new McpAuditRecord(
                    subject, qualifiedName, summary, McpCallStatus.ERROR, Instant.now()));
            throw failure;
        }
    }

    @Override
    public List<McpToolDescriptor> tools() {
        return List.copyOf(descriptors.values());
    }

    /**
     * 返回本次装配生效的工具权限策略。
     *
     * @return 权限策略
     */
    public McpToolPolicy policy() {
        return policy;
    }

    /**
     * 返回本次装配生效的速率限制器。
     *
     * @return 速率限制器
     */
    public McpRateLimiter rateLimiter() {
        return rateLimiter;
    }

    /**
     * 返回该工具所属的 MCP 服务器。
     *
     * @param qualifiedName 工具调用名
     * @return 服务器名称；未知工具返回空串
     */
    private String serverOf(String qualifiedName) {
        McpToolDescriptor descriptor = descriptors.get(qualifiedName);
        return descriptor == null ? "" : descriptor.serverName();
    }

    /**
     * 定位该工具所属的客户端。
     *
     * @param qualifiedName 工具调用名
     * @return 客户端
     * @throws IllegalStateException 工具未注册或所属服务器未连接时抛出
     */
    private McpClient clientFor(String qualifiedName) {
        McpToolDescriptor descriptor = descriptors.get(qualifiedName);
        if (descriptor == null) {
            throw new IllegalStateException(
                    "MCP 工具未注册: " + qualifiedName + "（已注册: " + descriptors.keySet() + "）");
        }
        McpClient client = clients.get(descriptor.serverName());
        if (client == null) {
            throw new IllegalStateException(
                    "MCP 工具 " + qualifiedName + " 所属的服务器 " + descriptor.serverName()
                            + " 未连接");
        }
        return client;
    }

    /**
     * 生成参数摘要 —— 承载「调了什么」而不落完整入参。
     *
     * <p><b>为什么在摘要这一层就脱敏</b>：摘要会被写进审计记录，
     * 而审计有<b>多条落盘路径</b>（server 的 {@code AuditService} 会 sanitize，
     * 但 starter 嵌入式路径的 {@code GovernanceAuditStoreRecorder} <b>不脱敏</b>）。
     * 把脱敏放在产生摘要的地方，才能保证「无论从哪条路径落盘，
     * 摘要里都没有凭据明文」—— 而不是在下游逐条路径补正则（那是巧合式覆盖，
     * 不是设计保证）。
     *
     * @param arguments 调用参数
     * @return 参数摘要
     */
    private static String summarize(Map<String, Object> arguments) {
        if (arguments.isEmpty()) {
            return "{}";
        }
        List<String> keys = new ArrayList<>(arguments.keySet());
        java.util.Collections.sort(keys);
        StringBuilder builder = new StringBuilder("{");
        for (int index = 0; index < keys.size(); index++) {
            if (index > 0) {
                builder.append(", ");
            }
            String key = keys.get(index);
            builder.append(key).append("=")
                    .append(summarizeValue(key, arguments.get(key)));
        }
        return builder.append("}").toString();
    }

    /**
     * 生成单个参数的摘要值 —— 敏感键一律遮蔽。
     *
     * @param key   参数名
     * @param value 参数值
     * @return 摘要值
     */
    private static String summarizeValue(String key, Object value) {
        if (CredentialRedactor.isSensitive(key)) {
            return CredentialRedactor.MASK;
        }
        return abbreviate(String.valueOf(value));
    }

    /**
     * 缩写参数值，避免完整入参（含可能含凭据的原文）整体落进审计。
     *
     * @param value 参数值的字符串形态
     * @return 缩写后的值
     */
    private static String abbreviate(String value) {
        int maxLength = 64;
        if (value == null) {
            return "null";
        }
        if (value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, maxLength) + "…(共 " + value.length() + " 字符)";
    }
}
