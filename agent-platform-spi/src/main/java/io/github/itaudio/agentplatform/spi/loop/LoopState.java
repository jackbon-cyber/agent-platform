package io.github.itaudio.agentplatform.spi.loop;

/**
 * 闭环状态枚举 —— 一个问题从被发现到被关闭，中间经过的六个状态。
 *
 * <p><b>为什么是固定六个而不是可配置的状态集合</b>：
 * 状态机是闭环的骨架，它定义了「什么叫闭环完成」这个组织级共识。
 * 做成可配置的，意味着任何人都能改掉「闭环完成」的含义 ——
 * 那与「推进权矩阵做成配置」是同一个错误的两种表现。
 * 详见 ADR-0011。
 *
 * <p><b>零技术栈</b>：本枚举只用 JDK 类型。
 */
public enum LoopState {

    /**
     * 问题已发现并完成初步归因，等待修复。
     *
     * <p>由 FIND 角色推进。准入证据是完整的失败取证与失败分类。
     */
    TODO,

    /**
     * 修复已交付并部署，等待独立复验。
     *
     * <p>由 FIX 角色推进。准入证据是修复分支、修复提交、部署构建、目标构建与自测结果。
     */
    DONE,

    /**
     * 目标构建上复验通过，问题关闭。
     *
     * <p>由 VERIFY 角色推进。准入证据包含复验版本与执行记录。
     */
    RESOLVE,

    /**
     * 复验未通过，或修复引入了新问题。
     *
     * <p>由 VERIFY 角色推进。准入证据<b>必须</b>包含与首次失败的对比证据 ——
     * 没有对比证据，就无法判断是修复没生效、还是修错了地方、还是原结论本就不成立。
     */
    REOPEN,

    /**
     * 外部条件不足，无法继续。
     *
     * <p>由 VERIFY 角色推进。准入证据是缺失条件、解除条件与受影响的测试范围。
     * 这个状态的用途是把「条件不具备」与「修不好」区分开 ——
     * 前者不该消耗研发排期。
     */
    BLOCK,

    /**
     * 业务确认不是缺陷，无需修复。
     *
     * <p>由 BUSINESS 角色推进。准入证据是裁定人、业务口径与判断依据。
     */
    REJECT;

    /**
     * 返回该状态的稳定标识 —— 用于持久化与对外呈现。
     *
     * <p><b>为什么不用 {@code name()}</b>：枚举成员名是大写常量，
     * 而持久化与 API 呈现习惯用小写短横线形式。分离两者，
     * 使后续调整枚举成员名不会破坏已落库的数据。
     *
     * @return 状态标识；不可为 {@code null}
     */
    public String id() {
        return switch (this) {
            case TODO -> "todo";
            case DONE -> "done";
            case RESOLVE -> "resolve";
            case REOPEN -> "reopen";
            case BLOCK -> "block";
            case REJECT -> "reject";
        };
    }

    /**
     * 按稳定标识解析状态。
     *
     * @param id 状态标识；不可为空白
     * @return 对应的状态
     * @throws IllegalArgumentException 标识为空或无法识别时抛出
     */
    public static LoopState fromId(String id) {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("状态标识不能为空");
        }
        String trimmed = id.trim();
        for (LoopState state : values()) {
            if (state.id().equals(trimmed)) {
                return state;
            }
        }
        throw new IllegalArgumentException("无法识别的状态标识: " + id);
    }
}
