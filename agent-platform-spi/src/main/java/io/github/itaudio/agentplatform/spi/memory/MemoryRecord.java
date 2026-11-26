package io.github.itaudio.agentplatform.spi.memory;

import java.time.Instant;

/**
 * 一条长期记忆记录。
 *
 * <p><b>归属信息是记录的一部分，不是查询参数</b>（R-T5-1）：
 * {@code tenantId} 与 {@code ownerKey} 随记录一同持久化，
 * 存储层据此在每次检索时强制过滤。
 * 记录上带着归属信息，也让「这条记录属于谁」成为可审计的事实。
 *
 * <p><b>零技术栈</b>：本 record 只用 JDK 类型。
 *
 * @param id        记录标识；不可为空白
 * @param tenantId  租户标识；不可为空白
 * @param ownerKey  归属主体标识；不可为空白
 * @param content   记忆内容；不可为 {@code null}
 * @param weight    权重，取值区间 {@code [0, 1]}；不可为 {@code null}
 * @param createdAt 创建时间；不可为 {@code null}
 */
public record MemoryRecord(
        String id,
        String tenantId,
        String ownerKey,
        String content,
        double weight,
        Instant createdAt) {

    /**
     * 规范化构造：校验必填字段与权重取值区间。
     *
     * @throws IllegalArgumentException 任一字段非法时抛出
     */
    public MemoryRecord {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("记录标识不能为空");
        }
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalArgumentException("租户标识不能为空");
        }
        if (ownerKey == null || ownerKey.isBlank()) {
            throw new IllegalArgumentException("归属主体标识不能为空");
        }
        if (content == null) {
            throw new IllegalArgumentException("记忆内容不能为空");
        }
        if (weight < 0.0d || weight > 1.0d || Double.isNaN(weight)) {
            throw new IllegalArgumentException("权重必须为 0 到 1 之间的数值，实际为: " + weight);
        }
        if (createdAt == null) {
            throw new IllegalArgumentException("创建时间不能为空");
        }
        id = id.trim();
        tenantId = tenantId.trim();
        ownerKey = ownerKey.trim();
    }

    /**
     * 返回该记录的归属作用域。
     *
     * @return 作用域
     */
    public MemoryScope scope() {
        return new MemoryScope(tenantId, ownerKey);
    }
}
