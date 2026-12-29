package io.github.itaudio.agentplatform.spi.planning;

/**
 * 执行计划中的一步。
 *
 * <p>为什么步骤以列表承载而不是集合：执行有严格顺序，
 * 用无序集合会让恢复按哈希顺序跑（先第 4 步再第 3 步）。
 *
 * @param stepId 步骤标识（计划内唯一）
 * @param toolId 目标工具标识；纯推理步骤可为空白
 * @param description 步骤说明（为什么做这一步）
 */
public record PlanStep(String stepId, String toolId, String description) {

    /** 构造并校验计划步骤。 */
    public PlanStep {
        if (stepId == null || stepId.isBlank()) {
            throw new IllegalArgumentException("计划步骤标识不能为空");
        }
        stepId = stepId.trim();
        toolId = toolId == null ? "" : toolId.trim();
        description = description == null ? "" : description.trim();
    }
}
