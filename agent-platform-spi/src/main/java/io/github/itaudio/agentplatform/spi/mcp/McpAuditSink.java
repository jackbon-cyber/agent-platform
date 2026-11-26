package io.github.itaudio.agentplatform.spi.mcp;

import java.time.Instant;
import java.util.List;

/**
 * MCP 调用审计的记录与检索通道。
 *
 * <p><b>为什么是契约</b>：spec 要求「审计记录可按工具名与时间检索」。
 * 若检索只是某个实现类的私有方法，面向契约编程的调用方就拿不到审计内容，
 * 「记录了审计」便只剩一句自述 —— 与记忆契约的归档可追溯同一条道理。
 *
 * <p><b>零技术栈</b>：只用 JDK 类型（{@link Instant}、字符串与集合）。
 */
public interface McpAuditSink {

    /**
     * 记录一次 MCP 调用。
     *
     * @param record 审计记录；不可为 {@code null}
     */
    void record(McpAuditRecord record);

    /**
     * 按工具名与时间范围检索审计记录。
     *
     * <p>实现 SHALL 返回<b>按时间升序</b>排列的记录。
     *
     * @param toolName 工具的调用名；为空表示不限工具
     * @param from     起始时间（含）；为 {@code null} 表示不限下界
     * @param to       结束时间（含）；为 {@code null} 表示不限上界
     * @return 命中的审计记录列表；无命中时返回空列表
     */
    List<McpAuditRecord> query(String toolName, Instant from, Instant to);

    /**
     * 返回全部审计记录，按时间升序。
     *
     * @return 审计记录列表；无记录时返回空列表
     */
    default List<McpAuditRecord> all() {
        return query(null, null, null);
    }
}
