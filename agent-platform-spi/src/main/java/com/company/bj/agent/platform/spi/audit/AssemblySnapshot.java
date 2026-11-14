package com.company.bj.agent.platform.spi.audit;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Set;

/**
 * 装配审计快照 —— 一次<b>成功</b>装配的可审计留痕。
 *
 * <p>快照与 {@link AssemblyFailure} 是<b>独立契约</b>，不复用能力装配结果对象：
 * 前者记录"装配成了什么"，后者记录"装配为什么失败"。
 *
 * @param agentId 智能体标识（取自定义的身份元数据）
 * @param specVersion 定义版本（取自定义的身份元数据）
 * @param enabledCapabilities 已启用能力标识集合
 * @param effectiveModel 实际生效的模型标识
 * @param timeouts 各项超时设定；键为超时项名称，值为时长
 * @param assembledAt 装配时间戳
 */
public record AssemblySnapshot(
        String agentId,
        String specVersion,
        Set<String> enabledCapabilities,
        String effectiveModel,
        Map<String, Duration> timeouts,
        Instant assembledAt) {

    /**
     * 规范化构造：集合与映射缺省时补齐为空集合，避免 null 出现在本该非空的字段上。
     */
    public AssemblySnapshot {
        enabledCapabilities = enabledCapabilities == null ? Set.of() : Set.copyOf(enabledCapabilities);
        timeouts = timeouts == null ? Map.of() : Map.copyOf(timeouts);
    }
}
