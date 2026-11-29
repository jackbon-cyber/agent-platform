package io.github.itaudio.agentplatform.spi.loop;

/**
 * 闭环角色枚举 —— 谁有权推动任务项的状态。
 *
 * <p><b>为什么把监督角色也放在这里</b>：
 * {@link #SUPERVISOR} 与其余四个角色的性质不同 —— 它<b>没有任何状态推进权</b>。
 * 但把它排除在本枚举之外，会诱导实现方另设一个「不推进状态」的类型，
 * 于是「谁能推进」这个问题就分散在两个类型里，无法用一个矩阵表达。
 * 放进同一个枚举并给它空的可推进集合，是为了让「谁能推进」这个问题
 * <b>只有一个答案</b>。
 *
 * <p><b>零技术栈</b>：本枚举只用 JDK 类型。
 */
public enum LoopRole {

    /**
     * 发现与归因 —— 执行用例、取证、完成失败分类。
     *
     * <p>只能推进到 {@link LoopState#TODO}。
     */
    FIND,

    /**
     * 修复交付 —— 修复代码、构建部署、回写版本证据。
     *
     * <p>只能推进到 {@link LoopState#DONE}。
     */
    FIX,

    /**
     * 独立复验 —— 核对版本、沿原路径复验。
     *
     * <p>可推进到 {@link LoopState#RESOLVE}、{@link LoopState#REOPEN} 或 {@link LoopState#BLOCK}。
     */
    VERIFY,

    /**
     * 业务裁定 —— 判断这是不是缺陷。
     *
     * <p>只能推进到 {@link LoopState#REJECT}。
     */
    BUSINESS,

    /**
     * 监督 —— 观察执行健康（卡死、超时、连续失败）并发布重试指令。
     *
     * <p><b>没有任何状态推进权</b>。
     *
     * <p><b>为什么这是设计而不是遗漏</b>：文章说「执行健康问题可以自动恢复，
     * 业务判断问题必须由人拍板」。要让这条判据落地，监督角色必须在<b>权限上无法</b>
     * 推进业务状态 —— 只靠提示词写「你不要推进状态」，模型可能不听。
     * 它仍可向消息总线发布重试指令，但那是消息，不是任务项状态。
     */
    SUPERVISOR;

    /**
     * 返回该角色的稳定标识 —— 用于持久化与对外呈现。
     *
     * @return 角色标识；不可为 {@code null}
     */
    public String id() {
        return switch (this) {
            case FIND -> "find";
            case FIX -> "fix";
            case VERIFY -> "verify";
            case BUSINESS -> "business";
            case SUPERVISOR -> "supervisor";
        };
    }

    /**
     * 按稳定标识解析角色。
     *
     * @param id 角色标识；不可为空白
     * @return 对应的角色
     * @throws IllegalArgumentException 标识为空或无法识别时抛出
     */
    public static LoopRole fromId(String id) {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("角色标识不能为空");
        }
        String trimmed = id.trim();
        for (LoopRole role : values()) {
            if (role.id().equals(trimmed)) {
                return role;
            }
        }
        throw new IllegalArgumentException("无法识别的角色标识: " + id);
    }
}
