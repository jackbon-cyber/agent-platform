package io.github.itaudio.agentplatform.spi.execution.recovery;

import java.util.List;

/**
 * 恢复报告 —— 一次恢复的可审计结论。
 *
 * <p><b>它不能撒谎</b>：只要有任何一项被放弃，
 * {@link #fullyRecovered()} 就必须为假，并带上原因。
 * 「部分完成」被报成「成功」是恢复流程里最贵的错误：
 * 它让人停止追查一个其实还卡着的任务。
 *
 * @param sessionId       会话标识
 * @param instructionId   指令标识
 * @param resumedStepIds  已续跑的步骤
 * @param abandonedItems  被放弃的项及原因
 * @param planSource      续跑计划的来源说明
 */
public record RecoveryReport(
        String sessionId,
        String instructionId,
        List<String> resumedStepIds,
        List<AbandonedItem> abandonedItems,
        String planSource) {

    /**
     * 构造并校验报告。
     */
    public RecoveryReport {
        if (sessionId == null || sessionId.isBlank()) {
            throw new IllegalArgumentException("会话标识不能为空");
        }
        if (instructionId == null || instructionId.isBlank()) {
            throw new IllegalArgumentException("指令标识不能为空");
        }
        if (planSource == null || planSource.isBlank()) {
            throw new IllegalArgumentException("计划来源不能为空");
        }
        resumedStepIds = resumedStepIds == null ? List.of() : List.copyOf(resumedStepIds);
        abandonedItems = abandonedItems == null ? List.of() : List.copyOf(abandonedItems);
    }

    /**
     * 是否完全恢复。
     *
     * @return 没有任何放弃项返回 {@code true}
     */
    public boolean fullyRecovered() {
        return abandonedItems.isEmpty();
    }

    /**
     * 被放弃的一项。
     *
     * @param itemId 标识（调用或步骤）
     * @param reason 原因
     */
    public record AbandonedItem(String itemId, String reason) {

        /**
         * 构造并校验。
         */
        public AbandonedItem {
            if (itemId == null || itemId.isBlank()) {
                throw new IllegalArgumentException("被放弃项的标识不能为空");
            }
            if (reason == null || reason.isBlank()) {
                throw new IllegalArgumentException("被放弃项必须说明原因");
            }
        }
    }
}
