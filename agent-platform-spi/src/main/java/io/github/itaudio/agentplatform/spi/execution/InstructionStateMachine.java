package io.github.itaudio.agentplatform.spi.execution;

import java.util.Set;

/**
 * 指令状态机的<b>唯一</b>迁移规则来源。
 *
 * <p><b>为什么单独成类</b>：状态合法性一旦散落在 Service 的 if 分支里，
 * 「终态能不能改」「计划算不算完成」这类判断就会漂移。
 * 收敛到一处后，领域对象、存储实现与测试引用同一套规则。
 *
 * <p><b>两条硬规则</b>：
 * <ol>
 *   <li>终态<b>不可逆</b> —— {@code DONE}/{@code FAILED}/{@code CANCELLED} 之后没有任何迁移；</li>
 *   <li>只允许<b>前进</b>或<b>退出</b> —— 不允许 {@code VERIFYING} 无缘无故跳回 {@code PLANNING}。</li>
 * </ol>
 */
public final class InstructionStateMachine {

    /** 从 {@code PLANNING} 出发允许的目标。 */
    private static final Set<InstructionStatus> FROM_PLANNING =
            Set.of(InstructionStatus.EXECUTING, InstructionStatus.FAILED, InstructionStatus.CANCELLED);

    /** 从 {@code EXECUTING} 出发允许的目标。 */
    private static final Set<InstructionStatus> FROM_EXECUTING =
            Set.of(InstructionStatus.VERIFYING, InstructionStatus.FAILED, InstructionStatus.CANCELLED);

    /**
     * 从 {@code VERIFYING} 出发允许的目标。
     *
     * <p>回到 {@code EXECUTING} 是<b>合法</b>的：校验未达成时需要补做步骤。
     * 但回到 {@code PLANNING} 不合法 —— 计划已经定过，重规划必须新建指令。
     */
    private static final Set<InstructionStatus> FROM_VERIFYING =
            Set.of(InstructionStatus.DONE, InstructionStatus.EXECUTING,
                    InstructionStatus.FAILED, InstructionStatus.CANCELLED);

    private InstructionStateMachine() {
    }

    /**
     * 判断一次迁移是否合法。
     *
     * @param from 当前状态
     * @param to   目标状态
     * @return 合法返回 {@code true}
     */
    public static boolean canTransition(InstructionStatus from, InstructionStatus to) {
        if (from == null || to == null) {
            return false;
        }
        if (from.isTerminal()) {
            return false;
        }
        return switch (from) {
            case PLANNING -> FROM_PLANNING.contains(to);
            case EXECUTING -> FROM_EXECUTING.contains(to);
            case VERIFYING -> FROM_VERIFYING.contains(to);
            default -> false;
        };
    }

    /**
     * 校验一次迁移，不合法即抛出。
     *
     * @param from 当前状态
     * @param to   目标状态
     * @throws IllegalStateException 迁移不合法时抛出
     */
    public static void requireTransition(InstructionStatus from, InstructionStatus to) {
        if (!canTransition(from, to)) {
            throw new IllegalStateException("非法的指令状态迁移: " + from + " -> " + to);
        }
    }
}
