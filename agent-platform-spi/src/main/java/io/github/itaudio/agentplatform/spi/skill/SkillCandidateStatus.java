package io.github.itaudio.agentplatform.spi.skill;

/**
 * 候选技能的<b>治理状态</b>。
 *
 * <p><b>为什么状态是契约的一部分</b>：spec 要求
 * 「扫描未通过的候选 SHALL NOT 被晋升」、
 * 「处于待审批状态的候选技能 SHALL NOT 被自动晋升，SHALL NOT 进入可用技能集」。
 * 这些判定都必须发生在<b>能力自身</b>，
 * 因此「候选当前处于哪个状态」不能只是某个实现类的私有字段 ——
 * 面向契约编程的调用方需要读到它，才能判断某个候选为何没进可用技能集。
 *
 * <p><b>状态流转</b>：
 * <pre>
 *   PENDING_SCAN ──扫描通过──▶ PENDING_APPROVAL（需审批时）
 *        │                            │
 *        │                            ├──审批通过──▶ APPROVED ──▶ 进入可用技能集
 *        │                            └──审批拒绝──▶ REJECTED
 *        └──扫描未通过──▶ SCAN_FAILED（不晋升）
 * </pre>
 *
 * <p>只有 {@link #APPROVED} 的候选才可进入可用技能集。
 */
public enum SkillCandidateStatus {

    /** 待安全扫描 —— 尚未执行扫描。 */
    PENDING_SCAN("待扫描"),

    /** 扫描未通过 —— SHALL NOT 被晋升。 */
    SCAN_FAILED("扫描未通过"),

    /** 扫描通过但待人工审批 —— SHALL NOT 被自动晋升，也不进入可用技能集。 */
    PENDING_APPROVAL("待审批"),

    /** 审批通过 —— 可进入可用技能集。 */
    APPROVED("已批准"),

    /** 审批拒绝 —— SHALL NOT 进入可用技能集。 */
    REJECTED("已拒绝");

    /** 中文标签。 */
    private final String label;

    SkillCandidateStatus(String label) {
        this.label = label;
    }

    /**
     * 返回该状态的中文标签。
     *
     * @return 中文标签
     */
    public String label() {
        return label;
    }

    /**
     * 判断该状态是否允许晋升为可用技能。
     *
     * <p>只有 {@link #APPROVED} 为真 ——
     * 扫描未通过、待扫描、待审批、已拒绝<b>一律</b>不允许。
     *
     * @return 允许晋升返回 {@code true}
     */
    public boolean promotable() {
        return this == APPROVED;
    }
}
