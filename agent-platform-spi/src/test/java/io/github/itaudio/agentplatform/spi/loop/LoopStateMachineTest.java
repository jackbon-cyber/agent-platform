package io.github.itaudio.agentplatform.spi.loop;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 推进权矩阵契约测试。
 *
 * <p><b>为什么要笛卡尔积全量覆盖</b>：
 * 推进权矩阵是「分权原则」的唯一执行点。若只测「允许」的几条，
 * 新增状态或角色时容易漏掉「不该允许」的那些 ——
 * 而漏掉的恰恰是越权路径。
 */
class LoopStateMachineTest {

    /**
     * 推进权矩阵的期望值 —— 与 ADR-0011 一致。
     *
     * <p>刻意写成独立于实现的字面量：若实现与本表不一致，测试失败；
     * 若本表与实现一起被改，review 时能看到这两处同时变了。
     */
    private static final Map<LoopRole, Set<LoopState>> EXPECTED_MATRIX = Map.of(
            LoopRole.FIND, Set.of(LoopState.TODO),
            LoopRole.FIX, Set.of(LoopState.DONE),
            LoopRole.VERIFY, Set.of(LoopState.RESOLVE, LoopState.REOPEN, LoopState.BLOCK),
            LoopRole.BUSINESS, Set.of(LoopState.REJECT),
            LoopRole.SUPERVISOR, Set.of());

    @Test
    @DisplayName("推进权矩阵的笛卡尔积全量覆盖 —— 5 角色 × 6 状态 = 30 条")
    void 推进权矩阵_笛卡尔积全量覆盖() {
        int assertionCount = 0;
        for (LoopRole role : LoopRole.values()) {
            for (LoopState target : LoopState.values()) {
                boolean expected = EXPECTED_MATRIX.get(role).contains(target);
                assertEquals(expected, LoopStateMachine.canAdvance(role, target),
                        "角色 " + role + " 推进到 " + target
                                + " 的判定与期望不一致");
                assertionCount++;
            }
        }
        assertEquals(30, assertionCount, "笛卡尔积断言条数应为 5 × 6 = 30");
    }

    @Test
    @DisplayName("开发角色不能推进到验收通过")
    void fix角色不能推进到验收通过() {
        assertFalse(LoopStateMachine.canAdvance(LoopRole.FIX, LoopState.RESOLVE));
        assertFalse(LoopStateMachine.canAdvance(LoopRole.FIX, LoopState.REOPEN));
        assertFalse(LoopStateMachine.canAdvance(LoopRole.FIX, LoopState.BLOCK));
        assertFalse(LoopStateMachine.canAdvance(LoopRole.FIX, LoopState.REJECT));
    }

    @Test
    @DisplayName("发现角色只能推进到 todo")
    void 发现角色只能推进到todo() {
        assertTrue(LoopStateMachine.canAdvance(LoopRole.FIND, LoopState.TODO));
        for (LoopState other : EnumSet.complementOf(EnumSet.of(LoopState.TODO))) {
            assertFalse(LoopStateMachine.canAdvance(LoopRole.FIND, other),
                    "FIND 不应能推进到 " + other);
        }
    }

    @Test
    @DisplayName("验收角色不能推进到修复交付")
    void 验收角色不能推进到修复交付() {
        assertFalse(LoopStateMachine.canAdvance(LoopRole.VERIFY, LoopState.DONE));
        assertFalse(LoopStateMachine.canAdvance(LoopRole.VERIFY, LoopState.TODO));
    }

    @Test
    @DisplayName("业务角色不能推进到任何修复相关状态")
    void 业务角色不能推进到修复相关状态() {
        assertTrue(LoopStateMachine.canAdvance(LoopRole.BUSINESS, LoopState.REJECT));
        assertFalse(LoopStateMachine.canAdvance(LoopRole.BUSINESS, LoopState.TODO));
        assertFalse(LoopStateMachine.canAdvance(LoopRole.BUSINESS, LoopState.DONE));
        assertFalse(LoopStateMachine.canAdvance(LoopRole.BUSINESS, LoopState.RESOLVE));
    }

    @Test
    @DisplayName("监督角色没有任何状态推进权")
    void 监督角色没有任何状态推进权() {
        for (LoopState target : LoopState.values()) {
            assertFalse(LoopStateMachine.canAdvance(LoopRole.SUPERVISOR, target),
                    "SUPERVISOR 不应能推进到 " + target);
        }
        assertTrue(LoopStateMachine.allowedTargets(LoopRole.SUPERVISOR).isEmpty());
    }

    @Test
    @DisplayName("可推进状态集合可查询 —— 调用方不必试错")
    void 可推进状态集合可查询() {
        assertEquals(Set.of(LoopState.DONE),
                LoopStateMachine.allowedTargets(LoopRole.FIX));
        assertEquals(Set.of(LoopState.RESOLVE, LoopState.REOPEN, LoopState.BLOCK),
                LoopStateMachine.allowedTargets(LoopRole.VERIFY));
    }

    @Test
    @DisplayName("完整矩阵可查询且不可变")
    void 完整矩阵可查询且不可变() {
        Map<LoopRole, Set<LoopState>> matrix = LoopStateMachine.advanceMatrix();
        assertEquals(5, matrix.size());
        assertEquals(EXPECTED_MATRIX.get(LoopRole.VERIFY),
                matrix.get(LoopRole.VERIFY));
        assertThrows(UnsupportedOperationException.class,
                () -> matrix.put(LoopRole.FIND, Set.of(LoopState.RESOLVE)));
    }

    @Test
    @DisplayName("参数为 null 时抛错而不是静默返回 false")
    void 参数为null时抛错() {
        assertThrows(IllegalArgumentException.class,
                () -> LoopStateMachine.canAdvance(null, LoopState.TODO));
        assertThrows(IllegalArgumentException.class,
                () -> LoopStateMachine.canAdvance(LoopRole.FIND, null));
        assertThrows(IllegalArgumentException.class,
                () -> LoopStateMachine.allowedTargets(null));
    }

    @Test
    @DisplayName("状态与角色的稳定标识可往返解析")
    void 状态与角色的稳定标识可往返解析() {
        for (LoopState state : LoopState.values()) {
            assertEquals(state, LoopState.fromId(state.id()));
        }
        for (LoopRole role : LoopRole.values()) {
            assertEquals(role, LoopRole.fromId(role.id()));
        }
    }

    @Test
    @DisplayName("无法识别的标识抛可定位错误")
    void 无法识别的标识抛可定位错误() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> LoopState.fromId("not-a-state"));
        assertTrue(e.getMessage().contains("not-a-state"));
        assertThrows(IllegalArgumentException.class, () -> LoopState.fromId("  "));
        assertThrows(IllegalArgumentException.class, () -> LoopRole.fromId("not-a-role"));
    }

    @Test
    @DisplayName("矩阵的每个角色都有条目 —— 避免新增角色时漏配")
    void 矩阵的每个角色都有条目() {
        Map<LoopRole, Set<LoopState>> matrix = new EnumMap<>(LoopStateMachine.advanceMatrix());
        for (LoopRole role : LoopRole.values()) {
            assertTrue(matrix.containsKey(role), "角色 " + role + " 未在矩阵中登记");
        }
        for (LoopState state : LoopState.values()) {
            boolean anyRoleCanReach = false;
            for (LoopRole role : LoopRole.values()) {
                if (LoopStateMachine.canAdvance(role, state)) {
                    anyRoleCanReach = true;
                    break;
                }
            }
            assertTrue(anyRoleCanReach, "状态 " + state + " 没有任何角色可以推进到");
        }
    }

    @Test
    @DisplayName("状态序列图 —— 每个状态都登记了后继")
    void 状态序列图每个状态都登记了后继() {
        Map<LoopState, Set<LoopState>> graph = new EnumMap<>(LoopStateMachine.transitionGraph());
        for (LoopState state : LoopState.values()) {
            assertTrue(graph.containsKey(state), "状态 " + state + " 未在后继图中登记");
        }
    }

    @Test
    @DisplayName("终态没有后继 —— 任务项到达终态后不可再推进")
    void 终态没有后继() {
        assertTrue(LoopStateMachine.allowedSuccessors(LoopState.RESOLVE).isEmpty());
        assertTrue(LoopStateMachine.allowedSuccessors(LoopState.REJECT).isEmpty());
        assertFalse(LoopStateMachine.canTransition(LoopState.RESOLVE, LoopState.DONE));
        assertFalse(LoopStateMachine.canTransition(LoopState.REJECT, LoopState.DONE));
    }

    @Test
    @DisplayName("状态序列图 —— 主干路径合法")
    void 状态序列图主干路径合法() {
        assertTrue(LoopStateMachine.canTransition(LoopState.TODO, LoopState.DONE));
        assertTrue(LoopStateMachine.canTransition(LoopState.DONE, LoopState.RESOLVE));
        assertTrue(LoopStateMachine.canTransition(LoopState.DONE, LoopState.REOPEN));
        assertTrue(LoopStateMachine.canTransition(LoopState.DONE, LoopState.BLOCK));
        assertTrue(LoopStateMachine.canTransition(LoopState.REOPEN, LoopState.DONE));
        assertTrue(LoopStateMachine.canTransition(LoopState.BLOCK, LoopState.DONE));
        assertTrue(LoopStateMachine.canTransition(LoopState.BLOCK, LoopState.REJECT));
    }

    @Test
    @DisplayName("状态序列图 —— 跳步与重复流转非法")
    void 状态序列图跳步与重复流转非法() {
        assertFalse(LoopStateMachine.canTransition(LoopState.TODO, LoopState.RESOLVE),
                "不能从 todo 跳到 resolve");
        assertFalse(LoopStateMachine.canTransition(LoopState.TODO, LoopState.TODO),
                "不能重复进入同一状态");
        assertFalse(LoopStateMachine.canTransition(LoopState.DONE, LoopState.DONE));
        assertFalse(LoopStateMachine.canTransition(LoopState.DONE, LoopState.TODO),
                "不能倒退到 todo");
    }

    @Test
    @DisplayName("状态序列图与推进权矩阵必须一致 —— 任何一条边都须有角色能走")
    void 状态序列图与推进权矩阵必须一致() {
        for (Map.Entry<LoopState, Set<LoopState>> entry
                : LoopStateMachine.transitionGraph().entrySet()) {
            for (LoopState next : entry.getValue()) {
                boolean someRoleCanDoIt = false;
                for (LoopRole role : LoopRole.values()) {
                    if (LoopStateMachine.canAdvance(role, next)) {
                        someRoleCanDoIt = true;
                        break;
                    }
                }
                assertTrue(someRoleCanDoIt,
                        "边 " + entry.getKey().id() + " → " + next.id()
                                + " 没有任何角色可以走");
            }
        }
    }

    @Test
    @DisplayName("状态序列图不可变")
    void 状态序列图不可变() {
        Map<LoopState, Set<LoopState>> graph = LoopStateMachine.transitionGraph();
        assertThrows(UnsupportedOperationException.class,
                () -> graph.put(LoopState.TODO, Set.of(LoopState.RESOLVE)));
    }
}
