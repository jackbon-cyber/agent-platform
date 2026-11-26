package io.github.itaudio.agentplatform.spi.governance;

import java.time.Instant;

/**
 * 审计事件实体 —— 平台全量操作的审计记录。
 *
 * <p><b>每条事件至少包含</b>：操作主体（{@code actor}）、动作类型（{@code action}）、
 * 目标对象（{@code target}）、时间（{@code occurredAt}）与结果（{@code result}）。
 *
 * <p><b>不可被业务方直接修改或删除</b>：审计存储 SPI 只有"追加"与"检索"两个操作，
 * 没有 update / delete —— 业务方想改也改不了。
 *
 * @param tenantId   租户标识
 * @param actor      操作主体标识
 * @param action     动作类型（见 {@link AuditAction}）
 * @param target     目标对象标识
 * @param result     执行结果
 * @param detail     细节描述（已脱敏，不含凭据明文）
 * @param occurredAt 发生时刻
 */
public record AuditEvent(
        String tenantId,
        String actor,
        AuditAction action,
        String target,
        AuditResult result,
        String detail,
        Instant occurredAt) {

    /**
     * 构造并校验审计事件实体。
     *
     * @param tenantId   租户标识
     * @param actor      操作主体标识
     * @param action     动作类型
     * @param target     目标对象标识
     * @param result     执行结果
     * @param detail     细节描述
     * @param occurredAt 发生时刻
     * @throws IllegalArgumentException 必填项缺失时抛出
     */
    public AuditEvent {
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalArgumentException("租户标识不能为空");
        }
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
        if (detail == null) {
            throw new IllegalArgumentException("审计细节描述不能为空");
        }
        if (occurredAt == null) {
            throw new IllegalArgumentException("审计发生时刻不能为空");
        }
    }
}
