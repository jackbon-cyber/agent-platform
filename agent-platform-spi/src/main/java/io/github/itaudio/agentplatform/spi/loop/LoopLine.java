package io.github.itaudio.agentplatform.spi.loop;

/**
 * 闭环业务线枚举 —— 四条 Loop 的职责承担者。
 *
 * <p><b>为什么与 {@link LoopRole} 分成两个枚举</b>：
 * 两者语义不同，混在一起会破坏其中之一。
 *
 * <ul>
 *   <li>{@link LoopRole} —— <b>状态推进权</b>的持有者。它回答
 *       「谁能把任务项从 A 推到 B」。</li>
 *   <li>{@link LoopLine} —— <b>业务职责</b>的承担者。它回答
 *       「哪条线负责这件事」。</li>
 * </ul>
 *
 * <p><b>ASSET 为什么不在推进权矩阵里</b>：
 * spec 明确「ASSET SHALL NOT 参与问题判定」。回归资产沉淀把跑通路径
 * 转为候选，但「这个任务项是否解决」由 VERIFY 判定。
 * 若给 ASSET 一个推进权集合，就得为它编造一个「推进到什么状态」的语义 ——
 * 而它推进的业务对象是<b>技能库</b>，不是任务项。
 *
 * <p><b>所以 ASSET 是旁路</b>：{@code resolve} 之后它接手，
 * 产出资产候选，但任务项的状态轨迹到此为止。
 *
 * <p><b>零技术栈</b>：本枚举只用 JDK 类型。
 */
public enum LoopLine {

    /**
     * 发现线 —— 执行用例、取证、完成失败分类。
     *
     * <p>业务产物：失败取证与失败分类。
     * 对应推进角色：{@link LoopRole#FIND}。
     */
    FIND(LoopRole.FIND),

    /**
     * 修复线 —— 修复代码、构建部署、回写版本证据。
     *
     * <p>业务产物：修复提交与部署构建证据。
     * 对应推进角色：{@link LoopRole#FIX}。
     */
    FIX(LoopRole.FIX),

    /**
     * 复验线 —— 核对版本、独立复验。
     *
     * <p>业务产物：复验结论与版本核对结果。
     * 对应推进角色：{@link LoopRole#VERIFY}。
     */
    VERIFY(LoopRole.VERIFY),

    /**
     * 资产沉淀线 —— 把跑通路径转为回归资产候选。
     *
     * <p><b>无对应推进角色</b> —— 它不推进任务项状态，
     * 只把「跑通的路径」沉淀为技能库中的资产候选。
     */
    ASSET(null),

    /**
     * 业务裁定线 —— 判断这是不是缺陷。
     *
     * <p><b>为什么它是业务线但不在「四条 Loop」之列</b>：
     * spec 定义的<b>四条业务 Loop</b>是 FIND / FIX / VERIFY / ASSET ——
     * 它们构成「发现问题到沉淀资产」的完整闭环。
     * 业务裁定不在这条链路上：它是一个<b>旁路出口</b>，
     * 用于把「这不是缺陷」的问题直接关闭，不必走完整的修复流程。
     *
     * <p><b>为什么它仍有推进角色</b>：
     * 因为它确实要推进任务项状态（到 {@code reject}），
     * 那是 {@link LoopRole#BUSINESS} 的权责。
     * 它只是不属于「四条 Loop」这个闭环链路。
     *
     * <p><b>为什么把它放进本枚举而不是只在编排器里特判</b>：
     * 特判会在编排器里留下 {@code if (state == REJECT) ...} 这样的分支，
     * 每加一条旁路就要加一个分支。放进枚举则映射表是完整的。
     */
    BUSINESS_ADJUDICATION(LoopRole.BUSINESS);

    /**
     * 该业务线对应的推进角色；资产沉淀线为 {@code null}。
     */
    private final LoopRole advanceRole;

    /**
     * 构造业务线。
     *
     * @param advanceRole 对应的推进角色；资产沉淀线传 {@code null}
     */
    LoopLine(LoopRole advanceRole) {
        this.advanceRole = advanceRole;
    }

    /**
     * 返回该业务线对应的推进角色。
     *
     * @return 推进角色；资产沉淀线返回 {@code null}
     */
    public LoopRole advanceRole() {
        return advanceRole;
    }

    /**
     * 判断该业务线是否推进任务项状态。
     *
     * @return 推进状态时返回 {@code true}
     */
    public boolean advancesTaskState() {
        return advanceRole != null;
    }

    /**
     * 返回该业务线的稳定标识。
     *
     * @return 业务线标识；不可为 {@code null}
     */
    public String id() {
        return name().toLowerCase(java.util.Locale.ROOT);
    }
}
