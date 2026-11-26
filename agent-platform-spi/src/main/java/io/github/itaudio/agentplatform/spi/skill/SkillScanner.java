package io.github.itaudio.agentplatform.spi.skill;

/**
 * 技能安全扫描器契约 —— 可替换的技术栈接口。
 *
 * <p><b>为什么是契约</b>：spec 要求「晋升前 SHALL 对候选技能执行<b>安全扫描</b>」，
 * 而扫描手段（静态分析、模型审核、病毒扫描）是<b>部署侧选择</b> ——
 * 平台不能把某一种扫描器的类型写进能力实现。
 * 换扫描器只换实现类，契约与能力不变。
 *
 * <p><b>零技术栈</b>：本接口只用 JDK 类型 ——
 * 不出现任何扫描工具的类型。
 */
public interface SkillScanner {

    /**
     * 返回本扫描器的标识。
     *
     * <p><b>用途是部署配置与可诊断性</b>，不是能力标识 ——
     * 智能体定义中不出现本标识。
     *
     * @return 扫描器标识；不可为空白
     */
    String id();

    /**
     * 判断本扫描器在当前环境是否可用。
     *
     * <p>不可用时平台 SHALL 给出<b>可定位的明确错误</b>，
     * SHALL NOT 静默放行 —— 静默放行等于没有扫描。
     *
     * @return 可用返回 {@code true}
     */
    boolean available();

    /**
     * 对候选技能执行安全扫描。
     *
     * <p><b>实现必须真扫描</b>：返回「通过」意味着该技能确实过了这一关，
     * 而不是为了走通流程而恒返回通过。
     *
     * @param candidate 待扫描的候选技能；不可为 {@code null}
     * @return 扫描结论；不可为 {@code null}
     * @throws IllegalArgumentException 参数为 {@code null} 时抛出
     * @throws SkillScannerException 扫描执行失败时抛出（错误须可定位）
     */
    SkillScanResult scan(SkillCandidate candidate);

    /**
     * 技能安全扫描器的失败异常。
     *
     * <p>只携带字符串信息，零技术栈类型。
     */
    class SkillScannerException extends RuntimeException {

        /**
         * 以消息构造。
         *
         * @param message 错误消息；须可定位
         */
        public SkillScannerException(String message) {
            super(message);
        }

        /**
         * 以消息与原因构造。
         *
         * @param message 错误消息；须可定位
         * @param cause   原因
         */
        public SkillScannerException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
