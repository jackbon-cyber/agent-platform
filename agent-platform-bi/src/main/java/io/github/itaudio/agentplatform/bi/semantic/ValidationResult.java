package io.github.itaudio.agentplatform.bi.semantic;

import java.util.List;

/**
 * 校验结果 —— 聚合了全部失败项。
 *
 * <p><b>为什么一次性报告全部问题</b>：
 * 校验器的常见反模式是「遇到第一个错误就抛异常」。
 * 对手写 YAML 的本体作者，这意味着每改一处就要重跑一次、
 * 看一个错、改一次、再跑 —— 一份有二十处问题的本体要跑二十遍。
 * 聚合全部问题让作者一轮改完。
 *
 * @param issues  校验失败项；不可为 {@code null}
 * @param warnings 校验提示项；不可为 {@code null}
 */
public record ValidationResult(List<ValidationIssue> issues, List<String> warnings) {

    /**
     * 规范化构造：冻结集合。
     *
     * @throws IllegalArgumentException 任一集合为 {@code null} 时抛出
     */
    public ValidationResult {
        if (issues == null) {
            throw new IllegalArgumentException("校验失败项列表不能为空");
        }
        if (warnings == null) {
            throw new IllegalArgumentException("校验提示项列表不能为空");
        }
        issues = List.copyOf(issues);
        warnings = List.copyOf(warnings);
    }

    /**
     * 判断校验是否通过。
     *
     * @return 无失败项时为 {@code true}
     */
    public boolean valid() {
        return issues.isEmpty();
    }

    /**
     * 把全部失败项渲染为多行文本。
     *
     * @return 渲染后的文本；无失败项时返回「校验通过」
     */
    public String describe() {
        if (issues.isEmpty()) {
            return "校验通过";
        }
        StringBuilder builder = new StringBuilder();
        builder.append("本体校验失败，共 ").append(issues.size()).append(" 项：");
        for (ValidationIssue issue : issues) {
            builder.append(System.lineSeparator()).append("  ").append(issue.describe());
        }
        return builder.toString();
    }
}
