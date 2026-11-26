package io.github.itaudio.agentplatform.plugin.tool;

/**
 * 工具签名违规项 —— 携带「哪个工具类、哪个方法、哪个参数」的可定位信息。
 *
 * @param className 工具类全名
 * @param methodName 方法名
 * @param message 违规说明
 */
public record ToolViolation(String className, String methodName, String message) {

    /**
     * 返回可定位的完整描述。
     *
     * @return {@code 工具类#方法: 说明}
     */
    public String describe() {
        return className + "#" + methodName + ": " + message;
    }

    @Override
    public String toString() {
        return describe();
    }
}
