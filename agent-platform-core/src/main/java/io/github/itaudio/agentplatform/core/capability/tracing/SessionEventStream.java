package io.github.itaudio.agentplatform.core.capability.tracing;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;

/**
 * 会话事件流 —— 按运行隔离的有序事件通道。
 *
 * <p><b>用途</b>：前端通过它实时接收文本增量、思考增量、
 * 工具调用起止、工具结果增量与子智能体事件。
 *
 * <p><b>按运行隔离</b>：每个运行标识一条独立的事件通道。
 * 客户端订阅某个运行时，只收到该运行的事件 ——
 * 避免多用户场景下的事件串台。
 *
 * <p><b>有序性</b>：同一运行内的事件按发布顺序投递
 * （单 {@link Sinks.Many} 通道保证顺序）。
 *
 * <p><b>迟到订阅</b>：通道采用「重放 + 实时」模式 ——
 * 客户端订阅时先收到已缓存的历史事件，再接续实时事件，
 * 避免「订阅前发生的事件丢失」。
 *
 * <p><b>实现要点</b>：历史事件由 {@code replay()} 通道的历史缓冲承担，
 * 订阅与发布走同一条通道 —— 避免了「历史列表 + 实时通道」两套机制
 * 拼接时常见的重复投递与竞态。
 *
 * <p><b>资源管理（R-T4-F9）</b>：
 * <ul>
 *   <li>{@link #history(String)} 走<b>只读路径</b> —— 不创建通道，
 *       不存在的运行标识直接返回空列表；</li>
 *   <li>读取历史用 {@code take}/{@code limit} 明确截断并
 *       {@code dispose} 订阅，避免每次调用留下一个常驻订阅者。</li>
 * </ul>
 */
public final class SessionEventStream {

    /** 保留的历史事件条数上限 —— 防止长会话把内存撑爆。 */
    private static final int HISTORY_LIMIT = 1024;

    /** 单次历史读取最多取回的条数 —— 与通道的历史缓冲上限一致。 */
    private static final int HISTORY_READ_LIMIT = HISTORY_LIMIT;

    /** 运行标识 → 事件通道。 */
    private final Map<String, Sinks.Many<SessionEvent>> sinks = new ConcurrentHashMap<>();

    /** 构造事件流。 */
    public SessionEventStream() {
        // 默认构造：按需创建通道
    }

    /**
     * 订阅指定运行的事件流。
     *
     * <p>订阅时先回放已缓存的历史事件，再接续实时事件。
     *
     * @param runId 运行标识
     * @return 事件流
     * @throws IllegalArgumentException 运行标识为空白时抛出
     */
    public Flux<SessionEvent> events(String runId) {
        if (runId == null || runId.isBlank()) {
            throw new IllegalArgumentException("运行标识不能为空");
        }
        return sinkFor(runId).asFlux();
    }

    /**
     * 发布一条事件。
     *
     * @param event 事件
     * @throws IllegalArgumentException 事件为 {@code null} 时抛出
     */
    public void publish(SessionEvent event) {
        if (event == null) {
            throw new IllegalArgumentException("事件不能为空");
        }
        sinkFor(event.runId()).tryEmitNext(event);
    }

    /**
     * 清除指定运行的历史事件。
     *
     * <p>用于会话结束后的资源回收。
     *
     * @param runId 运行标识
     * @throws IllegalArgumentException 运行标识为空白时抛出
     */
    public void clear(String runId) {
        if (runId == null || runId.isBlank()) {
            throw new IllegalArgumentException("运行标识不能为空");
        }
        sinks.remove(runId);
    }

    /**
     * 返回指定运行已缓存的历史事件（只读快照）。
     *
     * <p><b>只读路径（R-T4-F9）</b>：本方法<b>不创建</b>通道 ——
     * 查询一个从未发布过事件的运行标识不会留下一个常驻的空通道。
     * 读取通过 {@code take}/{@code limit} 明确截断，并立即
     * {@code dispose} 订阅者，不留下常驻订阅。
     *
     * @param runId 运行标识
     * @return 历史事件列表
     * @throws IllegalArgumentException 运行标识为空白时抛出
     */
    public List<SessionEvent> history(String runId) {
        if (runId == null || runId.isBlank()) {
            throw new IllegalArgumentException("运行标识不能为空");
        }
        Sinks.Many<SessionEvent> sink = sinks.get(runId);
        if (sink == null) {
            return List.of();
        }
        List<SessionEvent> snapshot = new ArrayList<>();
        // 明确截断：最多取回 HISTORY_READ_LIMIT 条历史，
        // 取满即结束订阅（take 会 cancel 上游），随后 dispose 释放订阅者。
        sink.asFlux()
                .take(HISTORY_READ_LIMIT)
                .doOnNext(snapshot::add)
                .subscribe()
                .dispose();
        return Collections.unmodifiableList(snapshot);
    }

    /**
     * 返回指定运行的事件通道，不存在时创建。
     *
     * <p>采用 {@code replay()} 变体：既缓存历史事件供迟到订阅者回放，
     * 也向当前订阅者实时投递。
     *
     * @param runId 运行标识
     * @return 事件通道
     */
    private Sinks.Many<SessionEvent> sinkFor(String runId) {
        return sinks.computeIfAbsent(
                runId, key -> Sinks.many().replay().limit(HISTORY_LIMIT));
    }
}
