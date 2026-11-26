package io.github.itaudio.agentplatform.spi.sandbox;

/**
 * 一个沙箱实例的描述。
 *
 * <p><b>零技术栈</b>：本 record 只用 JDK 类型 ——
 * 不出现容器 ID、Pod 名等执行环境专有标识
 * （后端可把这些放进 {@link #metadata()}，但那只是字符串元数据）。
 *
 * @param key        隔离标识（含会话维度）；不可为 {@code null}
 * @param image      镜像标识；不可为空白
 * @param backendId  创建它的后端标识；不可为空白
 */
public record SandboxInstance(
        SandboxIsolationKey key,
        String image,
        String backendId) {

    /**
     * 规范化构造：校验必填字段。
     *
     * @throws IllegalArgumentException 任一字段非法时抛出
     */
    public SandboxInstance {
        if (key == null) {
            throw new IllegalArgumentException("沙箱隔离标识不能为空");
        }
        if (image == null || image.isBlank()) {
            throw new IllegalArgumentException("镜像标识不能为空");
        }
        if (backendId == null || backendId.isBlank()) {
            throw new IllegalArgumentException("后端标识不能为空");
        }
        image = image.trim();
        backendId = backendId.trim();
    }
}
