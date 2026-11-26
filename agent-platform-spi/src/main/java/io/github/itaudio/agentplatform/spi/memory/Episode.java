package io.github.itaudio.agentplatform.spi.memory;

import java.time.Instant;

/**
 * 一条情景记忆（一次经历）。
 *
 * <p><b>与 {@link MemoryRecord} 的分工</b>：情景记忆是「发生过的事」——
 * 它有<b>原始权重</b>（存储时写入的初始权重）与<b>归档标记</b>，
 * 但<b>不做衰减</b>：衰减是平台策略（{@code DecayPolicy}），
 * 由 core 在读取后作用于记录，而不写在存储契约里（R-T5-3）。
 *
 * <p><b>归档不删除</b>：归档的记忆退出活跃召回集，但内容仍可追溯、可审计。
 *
 * <p><b>零技术栈</b>：本 record 只用 JDK 类型。
 *
 * @param id        记录标识；不可为空白
 * @param tenantId  租户标识；不可为空白
 * @param ownerKey  归属主体标识；不可为空白
 * @param content   情景内容；不可为 {@code null}
 * @param weight    原始权重，取值区间 {@code [0, 1]}；不可为 {@code null}
 * @param createdAt 发生时间；不可为 {@code null}
 * @param archived  是否已归档（归档后退出活跃召回集但保留内容）
 */
public record Episode(
        String id,
        String tenantId,
        String ownerKey,
        String content,
        double weight,
        Instant createdAt,
        boolean archived) {

    /**
     * 规范化构造：校验必填字段与权重取值区间。
     *
     * @throws IllegalArgumentException 任一字段非法时抛出
     */
    public Episode {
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
            throw new IllegalArgumentException("情景内容不能为空");
        }
        if (weight < 0.0d || weight > 1.0d || Double.isNaN(weight)) {
            throw new IllegalArgumentException("权重必须为 0 到 1 之间的数值，实际为: " + weight);
        }
        if (createdAt == null) {
            throw new IllegalArgumentException("发生时间不能为空");
        }
        id = id.trim();
        tenantId = tenantId.trim();
        ownerKey = ownerKey.trim();
    }

    /**
     * 返回该情景的归属作用域。
     *
     * @return 作用域
     */
    public MemoryScope scope() {
        return new MemoryScope(tenantId, ownerKey);
    }
}
