package io.github.itaudio.agentplatform.server.service;

import io.github.itaudio.agentplatform.runtime.tenant.TenantFilter;
import io.github.itaudio.agentplatform.spi.governance.AuditAction;
import io.github.itaudio.agentplatform.spi.governance.AuditEvent;
import io.github.itaudio.agentplatform.spi.governance.AuditResult;
import io.github.itaudio.agentplatform.spi.governance.GovernanceAuditRecorder;
import io.github.itaudio.agentplatform.spi.governance.store.AuditEventStore;
import io.github.itaudio.agentplatform.spi.mcp.McpAuditRecord;
import io.github.itaudio.agentplatform.spi.mcp.McpAuditSink;
import io.github.itaudio.agentplatform.spi.mcp.McpCallStatus;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * 审计中心服务 —— 记录与检索平台治理面的全量操作。
 *
 * <p><b>覆盖范围</b>（由调用方决定记什么，本类保证记下来的都合格）：
 * 定义变更、发布与回滚、共享授权、凭据变更、工具调用与权限拒绝、运行成败。
 *
 * <p><b>检索维度</b>：操作主体、目标对象、动作类型、时间范围；
 * 结果<b>按时间升序</b>。
 *
 * <p><b>凭据不进审计</b>：细节描述在入库前经
 * {@link io.github.itaudio.agentplatform.server.crypto.CredentialLeakGuard} 脱敏 ——
 * 即便调用方不小心把凭据明文拼进细节描述里，
 * 入库的也已经是脱敏后的文本。
 *
 * <p><b>它是两套审计 SPI 的桥</b>：本类同时实现
 * {@link GovernanceAuditRecorder}（运行期动作 → 治理面审计）与
 * {@link McpAuditSink}（MCP 调用 → 治理面审计）。
 * 没有这座桥，MCP 工具调用与权限拒绝只落在
 * {@code InMemoryMcpAuditSink} 这个进程内存储里，
 * 永远进不了 {@code /api/v1/audit} ——
 * 「记了审计」与「审计中心能查到」是两回事。
 */
public final class AuditService implements GovernanceAuditRecorder, McpAuditSink {

    /** 审计事件存储。 */
    private final AuditEventStore auditEventStore;

    /** 租户过滤守卫。 */
    private final TenantFilter tenantFilter;

    /** 时钟。 */
    private final Clock clock;

    /**
     * 构造审计服务。
     *
     * @param auditEventStore 审计事件存储
     * @param tenantFilter    租户过滤守卫
     * @param clock           时钟
     */
    public AuditService(AuditEventStore auditEventStore, TenantFilter tenantFilter, Clock clock) {
        this.auditEventStore = auditEventStore;
        this.tenantFilter = tenantFilter;
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    /**
     * 记录一条审计事件。
     *
     * @param actor  操作主体标识
     * @param action 动作类型
     * @param target 目标对象标识
     * @param result 执行结果
     * @param detail 细节描述（入库前脱敏）
     */
    @Override
    public void record(
            String actor, AuditAction action, String target, AuditResult result, String detail) {
        if (actor == null || actor.isBlank()) {
            throw new IllegalArgumentException("审计操作主体不能为空");
        }
        if (action == null) {
            throw new IllegalArgumentException("审计动作类型不能为空");
        }
        if (target == null || target.isBlank()) {
            throw new IllegalArgumentException("审计目标对象不能为空");
        }
        if (result == null) {
            throw new IllegalArgumentException("审计执行结果不能为空");
        }
        auditEventStore.append(new AuditEvent(
                tenantFilter.currentTenant(), actor, action, target, result,
                sanitize(detail), Instant.now(clock)));
    }

    /**
     * 检索审计事件。
     *
     * @param actor  操作主体；不限时为 {@code null}
     * @param target 目标对象；不限时为 {@code null}
     * @param action 动作类型；不限时为 {@code null}
     * @param from   起始时刻（含）；不限时为 {@code null}
     * @param to     结束时刻（含）；不限时为 {@code null}
     * @return 审计事件列表，按时间升序
     */
    public List<AuditEvent> search(
            String actor, String target, AuditAction action, Instant from, Instant to) {
        return auditEventStore.search(actor, target, action, from, to);
    }

    /**
     * 返回审计事件总数。
     *
     * @return 事件总数
     */
    public long count() {
        return auditEventStore.count();
    }

    /**
     * 记录一次 MCP 调用 —— 桥接到治理面审计中心。
     *
     * <p><b>状态到动作的映射</b>：
     * <ul>
     *   <li>{@code PERMISSION_DENIED} → {@link AuditAction#PERMISSION_DENIED}（结果为 DENIED）；</li>
     *   <li>其余状态 → {@link AuditAction#TOOL_INVOKED}（成功为 SUCCESS，其余为 FAILURE）。</li>
     * </ul>
     * 权限拒绝单独成动作，是因为它的<b>处置</b>与普通调用失败不同 ——
     * 被拒绝的工具<b>未被执行</b>，这与「执行了但失败」必须可区分。
     *
     * @param record 审计记录；不可为 {@code null}
     */
    @Override
    public void record(McpAuditRecord record) {
        if (record == null) {
            throw new IllegalArgumentException("MCP 审计记录不能为空");
        }
        boolean denied = record.resultStatus() == McpCallStatus.PERMISSION_DENIED;
        AuditAction action = denied ? AuditAction.PERMISSION_DENIED : AuditAction.TOOL_INVOKED;
        AuditResult result = denied ? AuditResult.DENIED
                : (record.successful() ? AuditResult.SUCCESS : AuditResult.FAILURE);
        record(record.subject(), action, record.toolName(), result,
                "MCP 工具调用，状态 " + record.resultStatus()
                        + "，参数摘要 " + record.parameterSummary());
    }

    /**
     * 按工具名与时间范围检索 MCP 审计记录。
     *
     * <p><b>检索口径</b>：MCP 调用在治理面里的目标对象就是<b>工具调用名</b>，
     * 因此按目标对象检索即等价于按工具名检索。
     *
     * @param toolName 工具的调用名；为空表示不限工具
     * @param from     起始时间（含）；为 {@code null} 表示不限下界
     * @param to       结束时间（含）；为 {@code null} 表示不限上界
     * @return 命中的审计记录列表；无命中时返回空列表
     */
    @Override
    public List<McpAuditRecord> query(String toolName, Instant from, Instant to) {
        List<McpAuditRecord> matched = new ArrayList<>();
        for (AuditEvent event : search(null, toolName, null, from, to)) {
            if (event.action() != AuditAction.TOOL_INVOKED
                    && event.action() != AuditAction.PERMISSION_DENIED) {
                continue;
            }
            matched.add(new McpAuditRecord(
                    event.actor(),
                    event.target(),
                    extractParameterSummary(event.detail()),
                    event.result() == AuditResult.DENIED
                            ? McpCallStatus.PERMISSION_DENIED
                            : (event.result() == AuditResult.SUCCESS
                                    ? McpCallStatus.SUCCESS
                                    : McpCallStatus.TOOL_FAILED),
                    event.occurredAt()));
        }
        return List.copyOf(matched);
    }

    /**
     * 从细节描述中还原参数摘要。
     *
     * <p>参数摘要在写入时被拼在细节描述的固定位置 ——
     * 还原让 MCP 审计契约的「参数摘要」字段不至于在桥接后丢失。
     *
     * @param detail 细节描述；可为 {@code null}
     * @return 参数摘要；无法还原时返回空串
     */
    private static String extractParameterSummary(String detail) {
        if (detail == null) {
            return "";
        }
        String marker = "参数摘要 ";
        int index = detail.indexOf(marker);
        if (index < 0) {
            return "";
        }
        return detail.substring(index + marker.length()).trim();
    }

    /**
     * 对细节描述脱敏。
     *
     * <p>凭据明文即便被调用方拼进细节描述，入库的也已是脱敏文本。
     *
     * @param detail 细节描述
     * @return 脱敏后的描述
     */
    static String sanitize(String detail) {
        return io.github.itaudio.agentplatform.server.crypto.CredentialLeakGuard
                .sanitizeText(detail);
    }
}
