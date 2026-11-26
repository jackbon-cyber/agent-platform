package io.github.itaudio.agentplatform.core.capability.memory;

import io.github.itaudio.agentplatform.spi.capability.ShortTermMemoryPort;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 短期记忆的限额端口 —— 在平台层施加 {@code maxMessages} / {@code maxTokens} 上限。
 *
 * <p><b>为什么限额在 core 而不在 adapter</b>：限额是<b>平台策略</b>
 * （R-T5-3 同源原则）—— 「会话内最多留多少条消息」是平台口径，
 * 不是某一种会话存储的实现细节。把它留在 core：
 * <ul>
 *   <li>换会话载体（框架状态 / 自建存储）限额口径不变；</li>
 *   <li>adapter 只负责「把消息存到哪」，不必知道平台的上限是多少。</li>
 * </ul>
 *
 * <p><b>为什么不能只靠读取侧截断</b>：截断发生在读取侧时，
 * 已写入的消息仍在存储里无限增长 —— 那不是限额，是「显示时少看几条」。
 * 本实现在<b>写入侧</b>淘汰最旧的消息，使存储里的消息条数真的有界；
 * 并在读取侧返回<b>同一份</b>已受限的缓冲 ——
 * 「写入时淘汰」与「读到时看到」必须是同一份事实，不能各说各话。
 *
 * <p><b>淘汰顺序</b>：按写入顺序保留最新的 N 条（{@code maxMessages}），
 * 超出上限时淘汰最旧的。token 上限同理 —— 按估算长度从最旧的一条开始淘汰，
 * 直到总量落到上限内。
 *
 * <p><b>零技术栈</b>：本类只用 JDK 类型与平台契约。
 */
final class LimitedShortTermMemoryPort implements ShortTermMemoryPort {

    /** 被包装的底层端口。 */
    private final ShortTermMemoryPort delegate;

    /** 会话标识 → 该会话的消息文本（按写入顺序）。 */
    private final Map<String, List<String>> buffers = new LinkedHashMap<>();

    /** 消息条数上限；{@code null} 表示不限。 */
    private final Integer maxMessages;

    /** token 上限；{@code null} 表示不限。 */
    private final Integer maxTokens;

    /**
     * 创建限额端口。
     *
     * @param delegate    底层端口；不可为 {@code null}
     * @param maxMessages 消息条数上限；可为 {@code null}（不限）
     * @param maxTokens   token 上限；可为 {@code null}（不限）
     * @throws IllegalArgumentException 底层端口为 {@code null} 时抛出
     */
    LimitedShortTermMemoryPort(ShortTermMemoryPort delegate, Integer maxMessages, Integer maxTokens) {
        if (delegate == null) {
            throw new IllegalArgumentException("底层短期记忆端口不能为空");
        }
        this.delegate = delegate;
        this.maxMessages = maxMessages;
        this.maxTokens = maxTokens;
    }

    @Override
    public void append(String sessionId, String role, String text) {
        delegate.append(sessionId, role, text);
        List<String> buffer = buffers.computeIfAbsent(sessionId, ignored -> new ArrayList<>());
        buffer.add(text == null ? "" : text);
        enforceLimits(sessionId, buffer);
    }

    @Override
    public List<String> conversationContext(String sessionId) {
        // 读的是<b>同一份</b>已受限的缓冲 —— 写入时淘汰了什么，这里就看不到什么。
        // 底层端口的原始内容不直接返回：那会绕过限额，让「限额」名存实亡。
        List<String> buffer = buffers.get(sessionId);
        if (buffer != null) {
            return List.copyOf(buffer);
        }
        // 尚未经本端口写入过（例如由框架侧直接写入）—— 回落到底层端口的读取。
        return delegate.conversationContext(sessionId);
    }

    @Override
    public List<String> conversationContext() {
        return conversationContext(io.github.itaudio.agentplatform.core.capability.memory
                .LimitedShortTermMemoryPort.DEFAULT_SESSION_ID);
    }

    /** 默认会话标识 —— 与底层端口的默认槽位一致。 */
    private static final String DEFAULT_SESSION_ID = "default";

    /**
     * 施加条数与 token 上限 —— 从最旧的一条开始淘汰。
     *
     * @param sessionId 会话标识
     * @param buffer    该会话的消息缓冲
     */
    private void enforceLimits(String sessionId, List<String> buffer) {
        if (maxMessages != null) {
            while (buffer.size() > maxMessages) {
                buffer.remove(0);
            }
        }
        if (maxTokens == null) {
            return;
        }
        // token 上限：按字符数估算 —— 平台不引入分词器依赖。
        // 估算口径：每个 token 约 4 个字符。
        //
        // <b>语义</b>：缓冲的<b>总字符数</b>不得超过上限。
        // 超限时从最旧的一条开始淘汰，直到总量落回上限内。
        int budget = maxTokens * 4;
        int total = 0;
        for (String text : buffer) {
            total += text.length();
        }
        while (total > budget && !buffer.isEmpty()) {
            String oldest = buffer.remove(0);
            total -= oldest.length();
        }
    }
}
