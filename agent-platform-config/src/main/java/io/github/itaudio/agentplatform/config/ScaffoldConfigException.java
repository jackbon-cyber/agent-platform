package io.github.itaudio.agentplatform.config;

/**
 * 脚手架配置异常 —— 配置缺失、格式非法或必填项缺位时抛出。
 *
 * <p><b>为什么是「缺失即失败」而非「缺失即默认值」</b>：
 * 坐标写错、仓库地址写错若被默认值兜住，会一路带到发布阶段才暴露 ——
 * 错误离现场越远越贵。只有两个字段被显式豁免
 * （{@code observability.sampleRatio} 与 {@code platform.defaultTenant}），
 * 它们在契约里写明了默认值语义。
 */
public class ScaffoldConfigException extends RuntimeException {

    /**
     * 构造异常。
     *
     * @param message 失败原因
     */
    public ScaffoldConfigException(String message) {
        super(message);
    }

    /**
     * 构造异常。
     *
     * @param message 失败原因
     * @param cause 根因
     */
    public ScaffoldConfigException(String message, Throwable cause) {
        super(message, cause);
    }
}
