package io.github.itaudio.agentplatform.spi.sandbox;

/**
 * 沙箱隔离标识 —— 标识「哪个会话的哪个沙箱」。
 *
 * <p><b>为什么隔离标识必须含会话维度</b>（spec 要求）：
 * 一个会话 SHALL NOT 访问另一个会话的沙箱文件系统与执行环境。
 * 若隔离标识只有沙箱维度（如仅一个实例名），
 * 跨会话访问就无法在结构上被拒绝。
 * 因此本 record 把<b>会话标识</b>与<b>沙箱标识</b>并列，
 * 两者缺一不可。
 *
 * <p><b>零技术栈</b>：本 record 只用 JDK 类型。
 *
 * @param sessionId 会话标识；不可为空白
 * @param sandboxId 沙箱标识；不可为空白
 */
public record SandboxIsolationKey(String sessionId, String sandboxId) {

    /**
     * 规范化构造：校验两个维度均非空。
     *
     * @throws IllegalArgumentException 任一维度为空白时抛出
     */
    public SandboxIsolationKey {
        if (sessionId == null || sessionId.isBlank()) {
            throw new IllegalArgumentException("会话标识不能为空 —— 隔离标识必须含会话维度");
        }
        if (sandboxId == null || sandboxId.isBlank()) {
            throw new IllegalArgumentException("沙箱标识不能为空");
        }
        sessionId = sessionId.trim();
        sandboxId = sandboxId.trim();
    }

    /**
     * 返回用于外部系统的<b>复合标识</b>。
     *
     * <p>供后端把两个维度合成一个标识传递（例如容器名、集群工作负载名）。
     * 组合方式在本契约内<b>唯一</b>，避免各后端各自拼接导致隔离语义漂移。
     *
     * @return 复合标识
     */
    public String compositeId() {
        return sessionId + "/" + sandboxId;
    }
}
