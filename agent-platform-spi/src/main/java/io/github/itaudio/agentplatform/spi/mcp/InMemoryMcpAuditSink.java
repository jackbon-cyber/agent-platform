package io.github.itaudio.agentplatform.spi.mcp;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * MCP 调用审计的内存态参考实现。
 *
 * <p><b>为什么 spi 层提供参考实现</b>：与 {@code InMemoryLongTermStore} /
 * {@code InMemoryKnowledgeProvider} 同理 ——
 * 契约语义需要一个<b>始终执行</b>的承载者，
 * 否则「审计被记录」这条约束只在接了外部审计后端时才成立。
 * 部署侧接入真实审计中心时替换实现即可，契约不变。
 *
 * <p><b>线程安全</b>：用 {@link CopyOnWriteArrayList} 承载记录 ——
 * MCP 调用可能来自多个会话的并发请求。
 *
 * <p><b>零技术栈</b>：只用 JDK 类型。
 */
public final class InMemoryMcpAuditSink implements McpAuditSink {

    /** 审计记录，按写入顺序累积。 */
    private final List<McpAuditRecord> records = new CopyOnWriteArrayList<>();

    @Override
    public void record(McpAuditRecord record) {
        if (record == null) {
            throw new IllegalArgumentException("MCP 审计记录不能为空");
        }
        records.add(record);
    }

    @Override
    public List<McpAuditRecord> query(String toolName, Instant from, Instant to) {
        List<McpAuditRecord> matched = new ArrayList<>();
        for (McpAuditRecord record : records) {
            if (toolName != null && !toolName.isBlank() && !toolName.equals(record.toolName())) {
                continue;
            }
            Instant occurred = record.occurredAt();
            if (from != null && occurred.isBefore(from)) {
                continue;
            }
            if (to != null && occurred.isAfter(to)) {
                continue;
            }
            matched.add(record);
        }
        // 按时间升序 —— 检索结果的时间有序是契约的一部分。
        matched.sort(Comparator.comparing(McpAuditRecord::occurredAt));
        return List.copyOf(matched);
    }

    /**
     * 返回已记录的审计条数。
     *
     * @return 记录条数
     */
    public int size() {
        return records.size();
    }

    /**
     * 清空全部审计记录。
     */
    public void clear() {
        records.clear();
    }
}
