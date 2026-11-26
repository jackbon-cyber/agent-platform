package io.github.itaudio.agentplatform.spi.skill;

/**
 * 技能来源的加载失败记录 —— 单个来源加载失败时的留痕。
 *
 * <p><b>为什么失败必须被记录</b>：spec 明确要求
 * 「加载某个来源失败时，平台 SHALL <b>记录失败</b>并按配置决定是否阻断装配，
 * SHALL NOT 静默忽略」。
 * 若失败只体现在异常栈里，装配继续（降级）时就没有任何痕迹 ——
 * 用户会以为「配了三个来源、三个都加载成功」。
 *
 * <p><b>零技术栈</b>：本 record 只用 JDK 类型。
 *
 * @param sourceId 来源标识；不可为空白 —— 指明是哪个来源失败了
 * @param reason   失败原因；不可为空白 —— 须可定位
 */
public record SkillLoadFailure(String sourceId, String reason) {

    /**
     * 规范化构造：校验必填字段。
     *
     * @throws IllegalArgumentException 任一字段非法时抛出
     */
    public SkillLoadFailure {
        if (sourceId == null || sourceId.isBlank()) {
            throw new IllegalArgumentException("失败来源的标识不能为空");
        }
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("加载失败原因不能为空");
        }
        sourceId = sourceId.trim();
        reason = reason.trim();
    }
}
