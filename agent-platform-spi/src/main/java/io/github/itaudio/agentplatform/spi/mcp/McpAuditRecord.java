package io.github.itaudio.agentplatform.spi.mcp;

import java.time.Instant;

/**
 * MCP 调用的审计记录 —— 调用主体、工具名、参数摘要、结果状态与时间。
 *
 * <p><b>为什么是契约</b>：spec 要求
 * 「平台 SHALL 记录每次 MCP 调用的审计信息，包含调用主体、工具名、参数摘要、
 * 结果状态与时间」，且「审计记录可按工具名与时间检索」。
 * 这五个字段是<b>契约</b> —— 若它们散落在各实现的私有结构里，
 * 审计的可检索性与字段完整性就无法被守护。
 *
 * <p><b>参数摘要而非原文</b>：参数摘要承载「调了什么」这一事实，
 * 但不应把完整入参（含可能含凭据的原文）整体落进审计 ——
 * 与链路属性脱敏（tasks.md 9.10）是同一条约束。
 *
 * <p><b>零技术栈</b>：只用 JDK 类型（{@link Instant} 与字符串）。
 *
 * @param subject         调用主体（发起调用的会话 / 智能体标识）
 * @param toolName        工具的<b>调用名</b>（带命名空间前缀）
 * @param parameterSummary 参数摘要
 * @param resultStatus    结果状态（见 {@link McpCallStatus}）
 * @param occurredAt      发生时间
 */
public record McpAuditRecord(
        String subject,
        String toolName,
        String parameterSummary,
        McpCallStatus resultStatus,
        Instant occurredAt) {

    /**
     * 规范化构造：必填字段校验，时间缺省取当前时刻。
     *
     * @throws IllegalArgumentException 调用主体、工具名或结果状态为空时抛出
     */
    public McpAuditRecord {
        if (subject == null || subject.isBlank()) {
            throw new IllegalArgumentException("MCP 调用的调用主体不能为空");
        }
        if (toolName == null || toolName.isBlank()) {
            throw new IllegalArgumentException("MCP 调用的工具名不能为空");
        }
        if (resultStatus == null) {
            throw new IllegalArgumentException("MCP 调用的结果状态不能为空");
        }
        subject = subject.trim();
        toolName = toolName.trim();
        parameterSummary = parameterSummary == null ? "" : parameterSummary;
        occurredAt = occurredAt == null ? Instant.now() : occurredAt;
    }

    /**
     * 返回该次调用是否成功。
     *
     * @return 成功返回 {@code true}
     */
    public boolean successful() {
        return resultStatus == McpCallStatus.SUCCESS;
    }
}
