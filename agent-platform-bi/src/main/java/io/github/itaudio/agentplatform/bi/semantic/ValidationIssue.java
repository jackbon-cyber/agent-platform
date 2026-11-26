package io.github.itaudio.agentplatform.bi.semantic;

/**
 * 校验问题 —— 一条本体校验失败项。
 *
 * <p><b>为什么必须带文件路径与行号</b>：
 * 本体是**手写**的 YAML。一条「指标缺少口径表达式」的问题，
 * 若只说「某个指标有问题」，作者就得在几十个定义里逐个找；
 * 带上行号后，作者直接跳到那一行改。
 * spec 明确要求「每条问题含文件路径与行号」，这是本类存在的全部理由。
 *
 * @param filePath  出问题的文件路径；不可为空白
 * @param line      出问题的行号；1 起始，无法定位时为 {@link #UNKNOWN_LINE}
 * @param subject   问题主体的标识（指标 / 维度 / 实体的标识）；不可为空白
 * @param message   问题描述；不可为空白
 */
public record ValidationIssue(String filePath, int line, String subject, String message) {

    /**
     * 行号无法定位时的哨兵值。
     *
     * <p><b>为什么用 0 而不是抛异常</b>：
     * 「找不到行号」不该让整次校验失败 ——
     * 其余问题仍然是有价值的诊断信息。
     * 但它也**不能伪造**一个行号：
     * 指向错误位置的错误信息比没有位置的错误信息更糟。
     */
    public static final int UNKNOWN_LINE = 0;

    /**
     * 规范化构造：校验必填项。
     *
     * @throws IllegalArgumentException 任一必填项缺失时抛出
     */
    public ValidationIssue {
        if (filePath == null || filePath.isBlank()) {
            throw new IllegalArgumentException("校验问题的文件路径不能为空");
        }
        filePath = filePath.trim();
        if (subject == null || subject.isBlank()) {
            throw new IllegalArgumentException("校验问题的主体标识不能为空");
        }
        subject = subject.trim();
        if (message == null || message.isBlank()) {
            throw new IllegalArgumentException("校验问题的描述不能为空");
        }
        message = message.trim();
        if (line < 0) {
            throw new IllegalArgumentException("校验问题的行号不能为负数: " + line);
        }
    }

    /**
     * 把问题渲染为一行可读文本。
     *
     * <p>行号未知时省略行号部分 —— 输出「文件:行号 - 主体: 描述」，
     * 而非「文件:0 - ...」，因为 0 不是真实行号。
     *
     * @return 渲染后的文本
     */
    public String describe() {
        String location = line == UNKNOWN_LINE ? filePath : filePath + ":" + line;
        return location + " - " + subject + ": " + message;
    }
}
