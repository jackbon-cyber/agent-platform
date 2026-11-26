package io.github.itaudio.agentplatform.runtime.session;

import io.github.itaudio.agentplatform.spi.governance.SessionEvent;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;

/**
 * 会话事件流 —— 会话事件的<b>实时投递通道</b>。
 *
 * <p><b>为什么用 {@code replay}</b>：新订阅者（如前端刚打开页面）
 * 应当能看到<b>此前的全部事件</b> —— 否则刷新一次页面就丢掉历史，
 * 排障时无据可查。{@code replay(limit)} 让通道保留最近若干条事件，
 * 新订阅者先收到历史再收到实时流。
 *
 * <p><b>每会话一个通道</b>：会话之间的事件互不串流 ——
 * 一个通道承载一个会话的全部事件。
 *
 * <p><b>订阅不创建通道</b>：订阅一个尚无事件的会话时，
 * 后续首个事件到达才建立通道 —— 订阅本身不留下常驻资源。
 * 但一旦通道已存在，订阅者拿到的是<b>那个</b>通道的流，
 * 因此历史与实时事件都能收到。
 */
public final class SessionEventStream {

    /** 会话标识 → 事件通道。 */
    private final ConcurrentMap<String, Sinks.Many<SessionEvent>> channels = new ConcurrentHashMap<>();

    /** 每个通道保留的历史事件条数。 */
    private final int replayLimit;

    /**
     * 构造事件流。
     *
     * @param replayLimit 每个通道保留的历史事件条数
     */
    public SessionEventStream(int replayLimit) {
        if (replayLimit < 1) {
            throw new IllegalArgumentException("事件回放条数必须至少为 1: " + replayLimit);
        }
        this.replayLimit = replayLimit;
    }

    /**
     * 订阅某会话的事件流。
     *
     * <p>通道不存在时返回<b>空流</b>（不创建通道）——
     * 该会话尚无任何事件，也没有活跃的实时投递需求。
     * 通道已存在时返回其流：订阅者先收到回放的历史事件，再收到实时事件。
     *
     * @param sessionId 会话标识
     * @return 事件流
     */
    public Flux<SessionEvent> stream(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return Flux.empty();
        }
        Sinks.Many<SessionEvent> channel = channels.get(sessionId);
        if (channel == null) {
            return Flux.empty();
        }
        return channel.asFlux();
    }

    /**
     * 返回某会话的事件通道，不存在时创建。
     *
     * @param sessionId 会话标识
     * @return 事件通道
     */
    public Sinks.Many<SessionEvent> channelFor(String sessionId) {
        return channels.computeIfAbsent(
                sessionId, ignored -> Sinks.many().replay().limit(replayLimit));
    }

    /**
     * 投递一条事件。
     *
     * @param event 会话事件
     */
    public void publish(SessionEvent event) {
        if (event == null) {
            return;
        }
        channelFor(event.sessionId()).tryEmitNext(event);
    }

    /**
     * 关闭并移除某会话的事件通道。
     *
     * @param sessionId 会话标识
     */
    public void close(String sessionId) {
        Sinks.Many<SessionEvent> channel = channels.remove(sessionId);
        if (channel != null) {
            channel.tryEmitComplete();
        }
    }

    /**
     * 返回当前活跃的通道数量（供测试与运维观察）。
     *
     * @return 通道数量
     */
    public int activeChannelCount() {
        return channels.size();
    }

    /**
     * 返回某会话通道中已缓存的事件快照。
     *
     * @param sessionId 会话标识
     * @return 事件快照；通道不存在时为空列表
     */
    public List<SessionEvent> cached(String sessionId) {
        Sinks.Many<SessionEvent> channel = channels.get(sessionId);
        if (channel == null) {
            return List.of();
        }
        return channel.asFlux().collectList().block(java.time.Duration.ofSeconds(1));
    }
}
