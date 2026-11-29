package io.github.itaudio.agentplatform.spi.loop;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * 闭环状态机 —— 推进权矩阵以代码常量固化。
 *
 * <p><b>为什么推进权必须是代码常量，而不是配置或提示词</b>：
 * 闭环体系要落地「执行、修复和验收必须分权」这条原则。
 * 落到代码上，它必须表现为一个<b>可强制执行</b>的约束，而不是一条约定。
 *
 * <ul>
 *   <li><b>写进提示词</b> —— 提示词是给模型看的建议，模型可能遵守也可能不遵守；
 *       即使每次都遵守，也无法在代码层证明「它没有越权」。</li>
 *   <li><b>做成配置</b> —— 配置也是人写的，人会写错；写错时没有编译期检查，
 *       只会在生产环境表现为「某个角色越权推进了状态」，事后才发现。</li>
 * </ul>
 *
 * 更根本的问题是：<b>分权原则的价值恰恰在于它不被绕过</b>。
 * 一个「理论上能保证、实际上取决于每次执行是否守规矩」的机制，等于没有机制。
 * 因此本矩阵是 {@code static final}，编译期即固定。
 * 详见 ADR-0011。
 *
 * <p><b>为什么不给监督角色任何推进权</b>：
 * 「执行健康问题可以自动恢复，业务判断问题必须由人拍板」这条判据要落地，
 * 监督角色必须在权限上<b>无法</b>推进业务状态。
 * 它仍可发布重试指令 —— 那是消息，不是任务项状态。
 *
 * <p><b>零技术栈</b>：本类只用 JDK 类型。
 */
public final class LoopStateMachine {

    /**
     * 推进权矩阵 —— 角色 → 允许推进到的状态集合。
     *
     * <p>用 {@link LinkedHashMap} 是为了让迭代顺序稳定，便于错误信息与测试断言可复现。
     */
    private static final Map<LoopRole, Set<LoopState>> ADVANCE_MATRIX = buildMatrix();

    /**
     * 合法后继状态图 —— 状态 → 允许紧接着进入的状态集合。
     *
     * <p><b>为什么推进权矩阵不够，还需要这张图</b>：
     * 推进权矩阵回答「<b>谁</b>可以推进」，但不回答「<b>从哪</b>能推到哪」。
     * 只校验推进权时，{@code FIND → TODO} 可以被连续执行两次 ——
     * 第一次已经进入 todo，第二次仍满足推进权，于是任务项出现两条 todo 记录，
     * 轨迹分叉、证据重复。
     *
     * <p><b>这张图同时解决了并发推进的问题</b>：
     * 同一任务项被并发推进时，第一个执行者把状态推到 todo，
     * 第二个执行者随后发现「todo 的合法后继不含 todo」，被拒绝 ——
     * 「只有一条成功」因此是<b>由状态模型推导出来的</b>，
     * 而不是靠额外的锁或计数。
     *
     * <p><b>终态没有后继</b>：{@code resolve} 与 {@code reject} 的后继集合为空，
     * 任务项一旦到达终态就不能再被推进。
     */
    private static final Map<LoopState, Set<LoopState>> TRANSITION_GRAPH = buildTransitionGraph();

    /**
     * 构造推进权矩阵。
     *
     * @return 不可变的推进权矩阵
     */
    private static Map<LoopRole, Set<LoopState>> buildMatrix() {
        Map<LoopRole, Set<LoopState>> matrix = new LinkedHashMap<>();
        matrix.put(LoopRole.FIND, Set.of(LoopState.TODO));
        matrix.put(LoopRole.FIX, Set.of(LoopState.DONE));
        matrix.put(LoopRole.VERIFY,
                Set.of(LoopState.RESOLVE, LoopState.REOPEN, LoopState.BLOCK));
        matrix.put(LoopRole.BUSINESS, Set.of(LoopState.REJECT));
        // 监督角色刻意为空集：它观察执行健康并发布重试指令，但不推进业务状态。
        matrix.put(LoopRole.SUPERVISOR, Set.of());
        return Collections.unmodifiableMap(matrix);
    }

    /**
     * 构造合法后继状态图。
     *
     * <p>各条边的含义：
     * <ul>
     *   <li>{@code todo → done} —— 修复交付</li>
     *   <li>{@code done → resolve / reopen / block} —— 独立复验的三种结论</li>
     *   <li>{@code reopen → done / block} —— 重新修复，或条件不足而阻塞</li>
     *   <li>{@code block → done / reject} —— 条件解除后重新修复，或业务裁定不是缺陷</li>
     *   <li>{@code resolve} 与 {@code reject} —— 终态，无后继</li>
     * </ul>
     *
     * @return 不可变的后继状态图
     */
    private static Map<LoopState, Set<LoopState>> buildTransitionGraph() {
        Map<LoopState, Set<LoopState>> graph = new LinkedHashMap<>();
        graph.put(LoopState.TODO, Set.of(LoopState.DONE));
        graph.put(LoopState.DONE,
                Set.of(LoopState.RESOLVE, LoopState.REOPEN, LoopState.BLOCK));
        graph.put(LoopState.REOPEN, Set.of(LoopState.DONE, LoopState.BLOCK));
        graph.put(LoopState.BLOCK, Set.of(LoopState.DONE, LoopState.REJECT));
        graph.put(LoopState.RESOLVE, Set.of());
        graph.put(LoopState.REJECT, Set.of());
        return Collections.unmodifiableMap(graph);
    }

    /**
     * 私有构造函数 —— 本类是纯规则容器，不应被实例化。
     */
    private LoopStateMachine() {
    }

    /**
     * 判定某角色能否把任务项推进到某状态。
     *
     * @param role   发起推进的角色；不可为 {@code null}
     * @param target 目标状态；不可为 {@code null}
     * @return 允许推进时返回 {@code true}
     * @throws IllegalArgumentException 参数为 {@code null} 时抛出
     */
    public static boolean canAdvance(LoopRole role, LoopState target) {
        if (role == null) {
            throw new IllegalArgumentException("发起推进的角色不能为空");
        }
        if (target == null) {
            throw new IllegalArgumentException("目标状态不能为空");
        }
        return ADVANCE_MATRIX.get(role).contains(target);
    }

    /**
     * 返回某角色可推进的状态集合。
     *
     * <p>供错误信息与自检使用 —— 调用方不必通过试错来得知某角色能推进什么。
     *
     * @param role 角色；不可为 {@code null}
     * @return 允许的状态集合；不可变；无权限时为空集合
     * @throws IllegalArgumentException 参数为 {@code null} 时抛出
     */
    public static Set<LoopState> allowedTargets(LoopRole role) {
        if (role == null) {
            throw new IllegalArgumentException("角色不能为空");
        }
        return ADVANCE_MATRIX.get(role);
    }

    /**
     * 返回完整的推进权矩阵。
     *
     * @return 角色到可推进状态集合的映射；不可变
     */
    public static Map<LoopRole, Set<LoopState>> advanceMatrix() {
        Map<LoopRole, Set<LoopState>> snapshot = new LinkedHashMap<>();
        for (Map.Entry<LoopRole, Set<LoopState>> entry : ADVANCE_MATRIX.entrySet()) {
            snapshot.put(entry.getKey(), Collections.unmodifiableSet(
                    new LinkedHashSet<>(entry.getValue())));
        }
        return Collections.unmodifiableMap(snapshot);
    }

    /**
     * 返回某状态的合法后继状态集合。
     *
     * @param state 当前状态；不可为 {@code null}
     * @return 允许紧接着进入的状态集合；不可变；终态返回空集合
     * @throws IllegalArgumentException 参数为 {@code null} 时抛出
     */
    public static Set<LoopState> allowedSuccessors(LoopState state) {
        if (state == null) {
            throw new IllegalArgumentException("当前状态不能为空");
        }
        return TRANSITION_GRAPH.get(state);
    }

    /**
     * 判定从某状态能否紧接着进入另一状态。
     *
     * @param from 当前状态；不可为 {@code null}
     * @param to   目标状态；不可为 {@code null}
     * @return 允许这样流转时返回 {@code true}
     * @throws IllegalArgumentException 参数为 {@code null} 时抛出
     */
    public static boolean canTransition(LoopState from, LoopState to) {
        if (from == null) {
            throw new IllegalArgumentException("当前状态不能为空");
        }
        if (to == null) {
            throw new IllegalArgumentException("目标状态不能为空");
        }
        return TRANSITION_GRAPH.get(from).contains(to);
    }

    /**
     * 返回完整的后继状态图。
     *
     * @return 状态到合法后继集合的映射；不可变
     */
    public static Map<LoopState, Set<LoopState>> transitionGraph() {
        Map<LoopState, Set<LoopState>> snapshot = new LinkedHashMap<>();
        for (Map.Entry<LoopState, Set<LoopState>> entry : TRANSITION_GRAPH.entrySet()) {
            snapshot.put(entry.getKey(), Collections.unmodifiableSet(
                    new LinkedHashSet<>(entry.getValue())));
        }
        return Collections.unmodifiableMap(snapshot);
    }
}
