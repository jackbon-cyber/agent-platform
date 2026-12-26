package io.github.itaudio.agentplatform.spi.guardrails.store;

import io.github.itaudio.agentplatform.spi.guardrails.ApprovalRequest;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * 审批存储 SPI。
 *
 * <p><b>唯一约束</b>：同一租户下同一调用流水只能有一张<b>未决定</b>的审批单。
 * 否则会出现两张互相矛盾的审批，而执行方无法判断该信哪一张。
 *
 * <p>租户过滤由实现方按当前上下文强制注入。
 */
public interface ApprovalStore {

    /**
     * 创建审批单。
     *
     * @param approval 审批单
     * @return 创建后的审批单
     */
    ApprovalRequest create(ApprovalRequest approval);

    /**
     * 按标识查找。
     *
     * @param approvalId 审批单标识
     * @return 审批单；不存在时为空
     */
    Optional<ApprovalRequest> find(String approvalId);

    /**
     * 按调用流水查找最新的一张。
     *
     * @param toolCallId 调用流水标识
     * @return 审批单；不存在时为空
     */
    Optional<ApprovalRequest> findLatestByToolCall(String toolCallId);

    /**
     * 保存决定。
     *
     * @param approval 已决定的审批单
     * @return 保存后的审批单
     * @throws ApprovalDecisionConflictException 记录已被他人决定时抛出
     */
    ApprovalRequest saveDecision(ApprovalRequest approval);

    /**
     * 列出待审批（未决定且未过期）。
     *
     * @param now   当前时刻
     * @param limit 最多返回条数
     * @return 审批单列表
     */
    List<ApprovalRequest> listPending(Instant now, int limit);
}
