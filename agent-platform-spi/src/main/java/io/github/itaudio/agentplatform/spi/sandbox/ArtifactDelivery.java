package io.github.itaudio.agentplatform.spi.sandbox;

import java.time.Instant;

/**
 * 一次产物投递的记录。
 *
 * <p><b>为什么来源会话与来源沙箱是契约的一部分</b>（spec 要求）：
 * 「投递记录产物的<b>来源会话</b>与<b>来源沙箱</b>」——
 * 若这两个维度只是某个实现的私有字段，
 * 面向契约编程的调用方就拿不到「这份产物是谁产出的」这一事实，
 * 「记录包含来源会话标识」便只剩一句自述。
 *
 * <p><b>零技术栈</b>：本 record 只用 JDK 类型。
 *
 * @param artifactId 产物标识；不可为空白
 * @param sourceKey  来源沙箱的隔离标识（含会话维度）；不可为 {@code null}
 * @param filePath   来源文件路径；不可为空白
 * @param target     投递目标；不可为空白
 * @param deliveredAt 投递时间；不可为 {@code null}
 */
public record ArtifactDelivery(
        String artifactId,
        SandboxIsolationKey sourceKey,
        String filePath,
        String target,
        Instant deliveredAt) {

    /**
     * 规范化构造：校验必填字段。
     *
     * @throws IllegalArgumentException 任一字段非法时抛出
     */
    public ArtifactDelivery {
        if (artifactId == null || artifactId.isBlank()) {
            throw new IllegalArgumentException("产物标识不能为空");
        }
        if (sourceKey == null) {
            throw new IllegalArgumentException("产物的来源沙箱标识不能为空");
        }
        if (filePath == null || filePath.isBlank()) {
            throw new IllegalArgumentException("产物的来源文件路径不能为空");
        }
        if (target == null || target.isBlank()) {
            throw new IllegalArgumentException("产物的投递目标不能为空");
        }
        if (deliveredAt == null) {
            throw new IllegalArgumentException("投递时间不能为空");
        }
        artifactId = artifactId.trim();
        filePath = filePath.trim();
        target = target.trim();
    }

    /**
     * 返回该产物的来源会话标识。
     *
     * @return 来源会话标识
     */
    public String sourceSessionId() {
        return sourceKey.sessionId();
    }

    /**
     * 返回该产物的来源沙箱标识。
     *
     * @return 来源沙箱标识
     */
    public String sourceSandboxId() {
        return sourceKey.sandboxId();
    }
}
