package io.github.itaudio.agentplatform.spi.sandbox;

/**
 * 沙箱内一次命令的执行结果。
 *
 * <p><b>零技术栈</b>：本 record 只用 JDK 类型。
 *
 * @param exitCode 退出码；非负
 * @param output   标准输出与标准错误合并后的文本；不可为 {@code null}
 * @param timedOut 是否因超出执行超时而被终止
 */
public record SandboxExecution(int exitCode, String output, boolean timedOut) {

    /**
     * 规范化构造：校验退出码与输出。
     *
     * @throws IllegalArgumentException 任一字段非法时抛出
     */
    public SandboxExecution {
        if (exitCode < 0) {
            throw new IllegalArgumentException("退出码不能为负数，实际取值: " + exitCode);
        }
        if (output == null) {
            throw new IllegalArgumentException("执行输出不能为空");
        }
    }

    /**
     * 判断该次执行是否成功。
     *
     * @return 未超时且退出码为零时返回 {@code true}
     */
    public boolean succeeded() {
        return !timedOut && exitCode == 0;
    }
}
