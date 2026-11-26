package io.github.itaudio.agentplatform.core.capability.port;

import io.github.itaudio.agentplatform.spi.port.PortBindingRecord;
import io.github.itaudio.agentplatform.spi.port.PortResolution;

/**
 * 端口绑定结果 —— 记录「某个端口的解析结果被接到能力侧哪个落点上」。
 *
 * <p><b>它与 {@link PortResolution} 的分工</b>：
 * {@code PortResolution} 回答「选了谁」（端口层的视角），
 * 本记录回答「接到了哪里」（能力层的视角）。
 * 两者合起来才构成完整的「装配结果可追溯」——
 * 快照据此能同时回答「用了哪个实现」与「它进了哪个能力」。
 *
 * <p><b>为什么本类与 {@link PortBindingRecord} 内容相同</b>：
 * {@code PortBindingRecord} 在 spi 层（快照要落盘它），
 * 本类是能力侧的<b>同形视图</b> ——
 * 让能力层的绑定器返回自己熟悉的类型，
 * 而跨层传递时转成 spi 契约。
 * 两份字段逐字相同，避免「同一件事两种表述」。
 *
 * <p><b>零技术栈</b>：本 record 只用 JDK 类型。
 *
 * @param portId            端口标识
 * @param implementationId  实现标识
 * @param capabilityId      接收该实例的能力标识
 * @param bindingTarget     能力侧落点的描述（如「知识检索后端注册表」）
 * @param degraded          被绑定的是否为降级实现
 * @param degradationReason 降级原因；未降级时为 {@code null}
 */
public record PortBindingResult(
        String portId,
        String implementationId,
        String capabilityId,
        String bindingTarget,
        boolean degraded,
        String degradationReason) {

    /**
     * 规范化构造：必填字段不可为空白。
     *
     * @throws IllegalArgumentException 必填字段为空白时抛出
     */
    public PortBindingResult {
        requireText(portId, "端口标识");
        requireText(implementationId, "实现标识");
        requireText(capabilityId, "能力标识");
        requireText(bindingTarget, "绑定落点");
        degradationReason = degraded && degradationReason == null ? "降级实现" : degradationReason;
    }

    /**
     * 以端口解析结果与能力侧落点构造绑定结果。
     *
     * @param resolution   端口解析结果；不可为 {@code null}
     * @param capabilityId 能力标识
     * @param bindingTarget 能力侧落点描述
     * @return 绑定结果
     */
    public static PortBindingResult of(
            PortResolution resolution, String capabilityId, String bindingTarget) {
        if (resolution == null) {
            throw new IllegalArgumentException("端口解析结果不能为空");
        }
        return new PortBindingResult(
                resolution.portId(),
                resolution.implementationId(),
                capabilityId,
                bindingTarget,
                resolution.degraded(),
                resolution.degradationReason());
    }

    /**
     * 转换为跨层传递的 spi 契约记录。
     *
     * @return spi 层的绑定记录
     */
    public PortBindingRecord toRecord() {
        return new PortBindingRecord(
                portId,
                implementationId,
                capabilityId,
                bindingTarget,
                degraded,
                degradationReason);
    }

    /**
     * 校验文本非空白。
     *
     * @param value    待校验文本
     * @param fieldName 字段名（用于报错信息）
     */
    private static void requireText(String value, String fieldName) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(fieldName + "不能为空");
        }
    }
}
