package io.github.itaudio.agentplatform.spi.observability;

/**
 * 评估样本 —— 一次可回放的执行结果。
 *
 * <p><b>它记录的是「输入 → 期望 → 实际」</b>，因此可以在不重跑真实工具的前提下
 * 检验提示词或策略的改动是否更好。
 *
 * <p><b>输入与输出都必须是脱敏后的文本</b>：样本会被长期保存用于回归比较，
 * 原样保存等于把隐私数据复制到第二个地方。
 *
 * @param sampleId       样本标识
 * @param sourceTraceId  来源追踪标识（来自哪次执行）
 * @param stepId         步骤标识
 * @param input          脱敏后的输入
 * @param expected       期望结果
 * @param actual         实际结果
 * @param failureReason  失败原因；成功时为 {@code null}
 */
public record EvalSample(
        String sampleId,
        String sourceTraceId,
        String stepId,
        String input,
        String expected,
        String actual,
        String failureReason) {

    /**
     * 构造并校验样本。
     *
     * @throws IllegalArgumentException 必填缺失时抛出
     */
    public EvalSample {
        if (sampleId == null || sampleId.isBlank()) {
            throw new IllegalArgumentException("样本标识不能为空");
        }
        if (sourceTraceId == null || sourceTraceId.isBlank()) {
            throw new IllegalArgumentException("来源追踪标识不能为空");
        }
        if (stepId == null || stepId.isBlank()) {
            throw new IllegalArgumentException("步骤标识不能为空");
        }
        if (input == null || input.isBlank()) {
            throw new IllegalArgumentException("输入不能为空");
        }
        if (expected == null) {
            throw new IllegalArgumentException("期望结果不能为空（无期望请用空字符串）");
        }
        if (actual == null) {
            throw new IllegalArgumentException("实际结果不能为空（无实际请用空字符串）");
        }
    }

    /**
     * 实际是否等于期望。
     *
     * @return 相等返回 {@code true}
     */
    public boolean matched() {
        return expected.equals(actual);
    }
}
