package io.github.itaudio.agentplatform.starter;

/**
 * 默认智能体 —— Starter 配置里登记的「默认装配哪个智能体与版本」。
 *
 * <p><b>为什么需要它</b>：业务工程引入 Starter 后，
 * 常常只有一个主智能体 —— 每次调用都要重复写
 * {@code runtime.invoke("my-agent", "1.0.0", sessionId, input)}
 * 是一种不必要的噪音，且智能体名一改就得改一堆调用点。
 * 把「默认智能体」做成一个<b>可注入的 Bean</b>，
 * 业务方注入它即可拿到已配置好的名称与版本。
 *
 * <p><b>配置键要么真生效，要么不登记</b>（R-T5-5）：
 * 本 Bean 只在 {@code agent-platform.agent-name} 与
 * {@code agent-platform.agent-version} <b>都配置了</b>时才存在 ——
 * 未配置时不产出空壳 Bean，避免「拿到了一个名字是空的默认智能体」
 * 这种比没有更糟的体验。
 *
 * <p><b>零技术栈</b>：只用 JDK 类型与平台契约类型。
 *
 * @param agentName    默认智能体名称
 * @param agentVersion 默认智能体版本
 */
public record DefaultAgent(String agentName, String agentVersion) {

    /**
     * 构造并校验默认智能体。
     *
     * @param agentName    默认智能体名称；不可为空白
     * @param agentVersion 默认智能体版本；不可为空白
     * @throws IllegalArgumentException 任一字段为空白时抛出
     */
    public DefaultAgent {
        if (agentName == null || agentName.isBlank()) {
            throw new IllegalArgumentException("默认智能体名称不能为空");
        }
        if (agentVersion == null || agentVersion.isBlank()) {
            throw new IllegalArgumentException("默认智能体版本不能为空");
        }
    }
}
