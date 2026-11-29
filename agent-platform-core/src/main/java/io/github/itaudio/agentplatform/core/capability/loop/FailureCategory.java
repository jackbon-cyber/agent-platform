package io.github.itaudio.agentplatform.core.capability.loop;

/**
 * 失败分类 —— 决定一个问题走哪条处理路径。
 *
 * <p><b>为什么分类必须发生在提单之前</b>：
 * 分类不是标签，是分流决定。
 * 不做分类时，脚本问题与配置异常会完整地消耗研发排期 ——
 * 文章实测中 9 条失败里有 3 条根本不是代码缺陷。
 *
 * <p><b>为什么每类都有明确去向</b>：
 * 一个分类如果不影响「谁来处理」，它就只是标签。
 * 四类分类对应四种不同的下游：
 * 代码缺陷进研发修复队列，其余三类各有自己的通道。
 */
public enum FailureCategory {

    /**
     * 代码缺陷 —— 需要研发修复。
     */
    CODE_DEFECT,

    /**
     * 自动化脚本自身失效 —— 走脚本维护通道，**不进研发修复队列**。
     */
    SCRIPT_INVALID,

    /**
     * 配置或环境异常 —— 走配置修复通道。
     */
    CONFIG_ERROR,

    /**
     * 前置条件不具备（如账号、授权、数据）—— 进阻塞状态，**不进修复路径**。
     */
    CONDITION_MISSING;

    /**
     * 返回该分类的稳定标识。
     *
     * @return 分类标识；不可为 {@code null}
     */
    public String id() {
        return switch (this) {
            case CODE_DEFECT -> "CODE_DEFECT";
            case SCRIPT_INVALID -> "SCRIPT_INVALID";
            case CONFIG_ERROR -> "CONFIG_ERROR";
            case CONDITION_MISSING -> "CONDITION_MISSING";
        };
    }

    /**
     * 判断该分类是否需要进入研发修复路径。
     *
     * @return 需要研发修复时返回 {@code true}
     */
    public boolean requiresCodeFix() {
        return this == CODE_DEFECT;
    }

    /**
     * 判断该分类是否应进入阻塞状态。
     *
     * @return 应阻塞时返回 {@code true}
     */
    public boolean blocksProgress() {
        return this == CONDITION_MISSING;
    }
}
