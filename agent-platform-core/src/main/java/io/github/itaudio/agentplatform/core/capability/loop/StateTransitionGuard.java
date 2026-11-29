package io.github.itaudio.agentplatform.core.capability.loop;

import io.github.itaudio.agentplatform.spi.loop.LoopRole;
import io.github.itaudio.agentplatform.spi.loop.LoopState;
import io.github.itaudio.agentplatform.spi.loop.LoopStateMachine;
import java.util.Set;

/**
 * 守卫一 —— 推进权判定。
 *
 * <p><b>为什么它是第一道守卫</b>：
 * 先判「谁有资格」，再谈「证据够不够」。
 * 顺序反了会让非授权角色收到「你缺字段 X」的错误信息 ——
 * 那既误导，又泄露了别处的证据结构。
 *
 * <p><b>职责边界</b>：本守卫只回答「这个角色能不能推到这个状态」，
 * 不看证据、不看版本 —— 后两者是另外两道守卫的事。
 * 三道守卫的顺序不可交换：证据清单随状态而异，版本校验仅在复验路径有意义。
 */
public final class StateTransitionGuard {

    /**
     * 判定一次状态推进是否被授权。
     *
     * @param role   发起推进的角色；不可为 {@code null}
     * @param target 目标状态；不可为 {@code null}
     * @throws IllegalStateException 推进权不足时抛出
     * @throws IllegalArgumentException 参数为 {@code null} 时抛出
     */
    public void checkAdvanceRight(LoopRole role, LoopState target) {
        if (role == null) {
            throw new IllegalArgumentException("发起推进的角色不能为空");
        }
        if (target == null) {
            throw new IllegalArgumentException("目标状态不能为空");
        }
        if (LoopStateMachine.canAdvance(role, target)) {
            return;
        }
        Set<LoopState> allowed = LoopStateMachine.allowedTargets(role);
        throw new IllegalStateException(
                "角色 " + role.id() + " 无权将任务项推进到 " + target.id()
                        + "；该角色仅可推进到 " + describeAllowed(allowed));
    }

    /**
     * 把允许的状态集合渲染成可读文本。
     *
     * @param allowed 允许的状态集合；不可为 {@code null}
     * @return 可读描述；空集合时说明该角色没有任何推进权
     */
    private static String describeAllowed(Set<LoopState> allowed) {
        if (allowed.isEmpty()) {
            return "（无 —— 该角色不具备任何状态推进权）";
        }
        StringBuilder builder = new StringBuilder();
        for (LoopState state : allowed) {
            if (builder.length() > 0) {
                builder.append(", ");
            }
            builder.append(state.id());
        }
        return builder.toString();
    }
}
