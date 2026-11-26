package io.github.itaudio.agentplatform.spi.skill;

/**
 * 候选技能的安全扫描结论。
 *
 * <p><b>扫描结论必须被记录</b>：spec 要求「晋升 SHALL 记录来源、扫描结论与时间」，
 * 且「扫描未通过的候选 SHALL NOT 被晋升」时
 * 「记录中包含扫描未通过的结论」。
 *
 * <p><b>零技术栈</b>：本 record 只用 JDK 类型 ——
 * 不出现任何扫描工具（SAST / 病毒扫描 / 模型审核）的类型。
 *
 * @param passed     扫描是否通过；{@code false} 表示候选 SHALL NOT 被晋升
 * @param conclusion 扫描结论（人类可读）；不可为空白 —— 失败时须说明原因
 * @param scannerId  扫描器标识；不可为空白 —— 记录「谁扫的」
 */
public record SkillScanResult(boolean passed, String conclusion, String scannerId) {

    /**
     * 规范化构造：校验必填字段。
     *
     * @throws IllegalArgumentException 任一字段非法时抛出
     */
    public SkillScanResult {
        if (conclusion == null || conclusion.isBlank()) {
            throw new IllegalArgumentException("扫描结论不能为空");
        }
        if (scannerId == null || scannerId.isBlank()) {
            throw new IllegalArgumentException("扫描器标识不能为空");
        }
        conclusion = conclusion.trim();
        scannerId = scannerId.trim();
    }

    /**
     * 构造一个「扫描通过」的结论。
     *
     * @param conclusion 扫描结论；不可为空白
     * @param scannerId  扫描器标识；不可为空白
     * @return 扫描结论
     */
    public static SkillScanResult passed(String conclusion, String scannerId) {
        return new SkillScanResult(true, conclusion, scannerId);
    }

    /**
     * 构造一个「扫描未通过」的结论。
     *
     * @param conclusion 未通过的原因；不可为空白
     * @param scannerId  扫描器标识；不可为空白
     * @return 扫描结论
     */
    public static SkillScanResult failed(String conclusion, String scannerId) {
        return new SkillScanResult(false, conclusion, scannerId);
    }
}
