package io.github.itaudio.agentplatform.adapter.execution.memory;

import io.github.itaudio.agentplatform.spi.guardrails.ApprovalRequest;
import io.github.itaudio.agentplatform.spi.guardrails.ApprovalStatus;
import io.github.itaudio.agentplatform.spi.guardrails.store.ApprovalDecisionConflictException;
import io.github.itaudio.agentplatform.spi.guardrails.store.ApprovalStore;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 内存态审批存储 —— 开发、测试与无数据库部署使用。
 *
 * <p><b>语义必须与数据库实现一致</b>：同一次调用只能有一张未决定的审批单、
 * 决定冲突必须报错而不是覆盖。
 */
public final class InMemoryApprovalStore implements ApprovalStore {

    /**
     * 租户来源。
     *
     * <p><b>为什么是函数而不是构造时固定下来的字符串</b>：
     * 数据库实现每次读写都按当前上下文解析租户（{@code tenantResolver.currentTenant()}）。
     * 内存实现若在构造时把租户定死，两者在多租户切换后的行为就会分叉 ——
     * 而契约测试跑的是同一组断言，分叉只会在生产里暴露。
     */
    private final java.util.function.Supplier<String> tenantSupplier;

    /** 审批单：标识 → 记录。 */
    private final Map<String, ApprovalRequest> approvals = new LinkedHashMap<>();

    /**
     * 构造存储（租户固定）。
     *
     * <p>保留此重载是为了不破坏既有调用方；多租户场景请用
     * {@link #InMemoryApprovalStore(java.util.function.Supplier)}。
     *
     * @param tenantId 租户标识
     */
    public InMemoryApprovalStore(String tenantId) {
        this(fixedTenant(tenantId));
    }

    /**
     * 构造存储（租户按需解析）。
     *
     * @param tenantSupplier 租户来源；不可为 {@code null}
     */
    public InMemoryApprovalStore(java.util.function.Supplier<String> tenantSupplier) {
        if (tenantSupplier == null) {
            throw new IllegalArgumentException("租户来源不能为空");
        }
        this.tenantSupplier = tenantSupplier;
    }

    /**
     * 当前租户标识。
     *
     * @return 租户标识
     * @throws IllegalStateException 来源返回空标识时抛出
     */
    private String tenantId() {
        String current = tenantSupplier.get();
        if (current == null || current.isBlank()) {
            throw new IllegalStateException("当前上下文的租户标识为空，拒绝执行未过滤的查询");
        }
        return current;
    }

    /**
     * 把固定租户包装成来源。
     *
     * @param tenantId 租户标识
     * @return 租户来源
     * @throws IllegalArgumentException 租户为空时抛出
     */
    private static java.util.function.Supplier<String> fixedTenant(String tenantId) {
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalArgumentException("租户标识不能为空");
        }
        return () -> tenantId;
    }

    @Override
    public synchronized ApprovalRequest create(ApprovalRequest approval) {
        if (!tenantId().equals(approval.tenantId())) {
            throw new IllegalArgumentException("审批单租户与存储租户不一致: " + approval.tenantId());
        }
        if (approvals.containsKey(approval.approvalId())) {
            throw new IllegalArgumentException("审批单标识重复: " + approval.approvalId());
        }
        boolean pendingExists = approvals.values().stream()
                .anyMatch(existing -> existing.toolCallId().equals(approval.toolCallId())
                        && existing.status() == ApprovalStatus.PENDING);
        if (pendingExists) {
            // 唯一约束的等价物：同一次调用不得有两张互相矛盾的待审批单。
            throw new IllegalArgumentException(
                    "该调用已有待审批的审批单: " + approval.toolCallId());
        }
        approvals.put(approval.approvalId(), approval);
        return approval;
    }

    @Override
    public synchronized Optional<ApprovalRequest> find(String approvalId) {
        ApprovalRequest approval = approvals.get(approvalId);
        if (approval == null || !tenantId().equals(approval.tenantId())) {
            return Optional.empty();
        }
        return Optional.of(approval);
    }

    @Override
    public synchronized Optional<ApprovalRequest> findLatestByToolCall(String toolCallId) {
        return approvals.values().stream()
                .filter(approval -> tenantId().equals(approval.tenantId()))
                .filter(approval -> approval.toolCallId().equals(toolCallId))
                .max(Comparator.comparing(ApprovalRequest::requestedAt));
    }

    @Override
    public synchronized ApprovalRequest saveDecision(ApprovalRequest approval) {
        ApprovalRequest existing = approvals.get(approval.approvalId());
        if (existing == null || !tenantId().equals(existing.tenantId())) {
            throw new IllegalArgumentException("审批单不存在: " + approval.approvalId());
        }
        if (existing.status() != ApprovalStatus.PENDING) {
            throw new ApprovalDecisionConflictException(
                    approval.approvalId(),
                    "审批单已被决定为 " + existing.status() + "，不得覆盖");
        }
        approvals.put(approval.approvalId(), approval);
        return approval;
    }

    @Override
    public synchronized List<ApprovalRequest> listPending(Instant now, int limit) {
        if (now == null) {
            throw new IllegalArgumentException("当前时刻不能为空");
        }
        if (limit <= 0) {
            throw new IllegalArgumentException("批量上限必须为正: " + limit);
        }
        List<ApprovalRequest> pending = new ArrayList<>();
        for (ApprovalRequest approval : approvals.values()) {
            if (!tenantId().equals(approval.tenantId())) {
                continue;
            }
            if (approval.status() != ApprovalStatus.PENDING) {
                continue;
            }
            if (approval.isExpired(now)) {
                // 过期的不再列出：它们无法被批准成有效批准。
                continue;
            }
            if (pending.size() >= limit) {
                break;
            }
            pending.add(approval);
        }
        pending.sort(Comparator.comparing(ApprovalRequest::requestedAt));
        return List.copyOf(pending);
    }
}
