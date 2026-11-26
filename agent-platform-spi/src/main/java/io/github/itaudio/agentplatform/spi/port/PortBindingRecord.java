package io.github.itaudio.agentplatform.spi.port;

/**
 * 端口绑定记录 —— 记录「某个端口的解析结果被接到能力侧哪个落点上」。
 *
 * <p><b>它与 {@link PortResolution} 的分工</b>：
 * {@code PortResolution} 回答「选了谁」（端口层的视角），
 * 本记录回答「接到了哪里」（能力层的视角）。
 * 两者合起来才构成完整的「装配结果可追溯」——
 * 快照据此能同时回答「用了哪个实现」与「它进了哪个能力」。
 *
 * <p><b>为什么放在 spi 层</b>：
 * 本记录会随装配快照<b>落盘</b>，而快照契约在 spi 层 ——
 * 放在 core 层会让 spi 无法引用，快照也就带不上这一段。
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
public record PortBindingRecord(
        String portId,
        String implementationId,
        String capabilityId,
        String bindingTarget,
        boolean degraded,
        String degradationReason) {

    /**
     * 规范化构造：必填字段不可为空白。
     *
     * <p><b>为什么在这里校验</b>：绑定记录会被写进装配快照并落盘；
     * 一个空的端口标识或能力标识会让快照失去追溯价值，
     * 而那时的报错信息与真正的装配问题无关。
     *
     * @throws IllegalArgumentException 必填字段为空白时抛出
     */
    public PortBindingRecord {
        requireText(portId, "端口标识");
        requireText(implementationId, "实现标识");
        requireText(capabilityId, "能力标识");
        requireText(bindingTarget, "绑定落点");
        degradationReason = degraded && degradationReason == null ? "降级实现" : degradationReason;
    }

    /**
     * 以端口解析结果与能力侧落点构造绑定记录。
     *
     * @param resolution   端口解析结果；不可为 {@code null}
     * @param capabilityId 能力标识
     * @param bindingTarget 能力侧落点描述
     * @return 绑定记录
     */
    public static PortBindingRecord of(
            PortResolution resolution, String capabilityId, String bindingTarget) {
        if (resolution == null) {
            throw new IllegalArgumentException("端口解析结果不能为空");
        }
        return new PortBindingRecord(
                resolution.portId(),
                resolution.implementationId(),
                capabilityId,
                bindingTarget,
                resolution.degraded(),
                resolution.degradationReason());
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
