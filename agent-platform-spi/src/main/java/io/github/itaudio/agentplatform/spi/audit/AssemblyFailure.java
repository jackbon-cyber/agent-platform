package io.github.itaudio.agentplatform.spi.audit;

import java.time.Instant;

/**
 * 装配失败记录 —— 装配期校验未通过时的留痕。
 *
 * <p>失败时<b>不</b>产出 {@link AssemblySnapshot}，但 SHALL 记录失败原因，
 * 原因文本中应指明冲突的能力对或缺失的依赖能力标识。
 *
 * @param agentId 智能体标识（取自定义的身份元数据）
 * @param reason 失败原因
 * @param failedAt 失败时间戳
 */
public record AssemblyFailure(
        String agentId,
        String reason,
        Instant failedAt) {
}
