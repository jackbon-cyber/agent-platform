package io.github.itaudio.agentplatform.spi.eval;

import io.github.itaudio.agentplatform.spi.port.CapabilityAware;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.util.List;

/**
 * 评估判定器端口 —— 第 14 层（评估体系）的判定侧边界。
 *
 * <p><b>「打分」与「判定理由」缺一不可</b>：
 * 只返回一个数字的判定器在评估体系里没有价值 ——
 * 分数只说明「这次是 0.72」，不说明「为什么」，
 * 而评估体系的主要用途是<b>诊断与改进</b>，
 * 不是刷榜。因此 {@link JudgeResult} 强制携带理由。
 *
 * <p><b>「聚合」由平台侧而非判定器侧负责</b>：
 * 聚合方式（加权平均、按指标分组、跨维度汇总）是<b>评估报告</b>的诉求，
 * 不同使用者有不同的聚合口径 ——
 * 把它写死进判定器契约，判定器就无法复用。
 * 因此判定器只对<b>单条样本</b>负责，聚合留给编排层。
 *
 * <p><b>零技术栈</b>：本接口只用 JDK 类型。
 */
public interface EvalJudgePort extends CapabilityAware {

    /** 端口标识。 */
    String PORT_ID = "eval.judge";

    /**
     * 能力维度键名 —— 声明本实现是否为降级实现。
     *
     * <p>取值约定为字符串 {@code "true"} / {@code "false"}。
     */
    String DEGRADED = PortCapability.DEGRADED;

    /**
     * 返回本实现的标识。
     *
     * @return 实现标识；不可为空白
     */
    String id();

    /**
     * 返回本实现声明的能力维度。
     *
     * @return 能力维度；不可为 {@code null}
     */
    PortCapability capability();

    /**
     * 对单条评估样本打分。
     *
     * @param sample 评估样本；不可为 {@code null}
     * @param actual 实际产出；不可为 {@code null}
     * @return 判定结果；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     * @throws EvalJudgeException 判定失败时抛出（错误须可定位）
     */
    JudgeResult judge(EvalDatasetPort.EvalSample sample, String actual);

    /**
     * 返回本判定器支持的指标名列表。
     *
     * <p><b>为什么要显式声明指标</b>：
     * 不同判定器支持的指标不同（精确匹配、语义相似度、规则命中、模型评审），
     * 调用方需要据此决定「哪些指标可以聚合、哪些不能」 ——
     * 否则会出现把不同量纲的分数直接平均的情况。
     *
     * @return 指标名列表；不可为 {@code null}
     */
    List<String> supportedMetrics();

    /**
     * 评估判定器端口的失败异常。
     *
     * <p><b>零技术栈</b>：本异常类型只携带字符串信息。
     */
    class EvalJudgeException extends RuntimeException {

        /**
         * 以消息构造。
         *
         * @param message 错误消息；须可定位
         */
        public EvalJudgeException(String message) {
            super(message);
        }

        /**
         * 以消息与原因构造。
         *
         * @param message 错误消息；须可定位
         * @param cause   原因
         */
        public EvalJudgeException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /**
     * 判定结果 —— 单条样本的分数与理由。
     *
     * @param metric     指标名；不可为空白
     * @param score      分数；取值区间由判定器定义，须落在 {@code [0, 1]}
     * @param reason     判定理由；不可为空白
     * @param passed     是否通过；由判定器按阈值判定
     */
    record JudgeResult(String metric, double score, String reason, boolean passed) {

        /**
         * 判定分数下界 —— 规范化分数区间的统一下界。
         */
        public static final double MIN_SCORE = 0.0d;

        /**
         * 判定分数上界 —— 规范化分数区间的统一上界。
         */
        public static final double MAX_SCORE = 1.0d;

        /**
         * 规范化构造：校验指标名、分数区间与理由。
         *
         * <p><b>为什么强制分数落在 {@code [0, 1]}</b>：
         * 分数区间不统一时，跨判定器聚合出的平均值毫无意义 ——
         * 一个判定器给百分制、另一个给 0-1，相加除以二必然得到荒谬的结论。
         * 强制统一区间，让聚合在数学上成立。
         *
         * @throws IllegalArgumentException 指标名为空白、分数越界或理由为空白时抛出
         */
        public JudgeResult {
            if (metric == null || metric.isBlank()) {
                throw new IllegalArgumentException("判定指标名不能为空");
            }
            if (Double.isNaN(score) || score < MIN_SCORE || score > MAX_SCORE) {
                throw new IllegalArgumentException(
                        "判定分数必须落在 [0, 1] 区间: " + score);
            }
            if (reason == null || reason.isBlank()) {
                throw new IllegalArgumentException("判定理由不能为空");
            }
            metric = metric.trim();
            reason = reason.trim();
        }
    }
}
