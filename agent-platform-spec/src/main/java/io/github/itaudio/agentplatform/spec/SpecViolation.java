package io.github.itaudio.agentplatform.spec;

/**
 * 单项校验违规。
 *
 * <p><b>定位信息</b>：{@code line} 与 {@code column} 给出违规在源文本中的位置。
 * 行列均按<b>1 起始</b>计数（与 YAML 解析器产出的标记一致）——
 * 第 1 行第 1 列是源文本的第一个字符。
 *
 * <p>非文本来源的校验（例如代码式构造的定义）没有位置信息，
 * 此时 {@code line} 与 {@code column} 均为 {@code null}，
 * 但 {@code field} 仍精确指出违规的字段路径。
 *
 * @param field  字段路径（如 {@code capabilities[0].config.topK}）
 * @param message 违规说明
 * @param line    行号（1 起始）；无位置信息时为 {@code null}
 * @param column  列号（1 起始）；无位置信息时为 {@code null}
 */
public record SpecViolation(
        String field,
        String message,
        Integer line,
        Integer column) {

    /**
     * 构造无位置信息的违规项。
     *
     * @param field   字段路径
     * @param message 违规说明
     */
    public SpecViolation(String field, String message) {
        this(field, message, null, null);
    }

    /**
     * 构造只有行号、没有列号的违规项。
     *
     * <p>用于「整段缺失」这类无单一字符位置的违规
     * （例如缺少必填字段 —— 缺失的位置没有精确到列）。
     *
     * @param field   字段路径
     * @param message 违规说明
     * @param line    行号（1 起始）
     */
    public SpecViolation(String field, String message, Integer line) {
        this(field, message, line, null);
    }
}
