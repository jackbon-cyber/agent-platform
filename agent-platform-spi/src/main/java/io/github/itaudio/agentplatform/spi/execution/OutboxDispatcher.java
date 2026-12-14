package io.github.itaudio.agentplatform.spi.execution;

import io.github.itaudio.agentplatform.spi.execution.store.OutboxStore;
import java.time.Clock;
import java.time.Instant;
import java.util.List;

/**
 * 发件箱投递器 —— 把已落库的事件推给外部。
 *
 * <p><b>投递语义是「至少一次」</b>：
 * 推送成功但与标记之间崩溃，会让同一条事件被推两次。
 * 这是发件箱不可避免的代价，因此<b>消费方必须按事件标识去重</b>。
 *
 * <p><b>失败不丢事件</b>：推送失败只增加尝试次数，事件仍在待发送集合里。
 * 丢弃失败事件等于把「业务已成功」这件事悄悄抹掉。
 */
public final class OutboxDispatcher {

    /** 发件箱存储。 */
    private final OutboxStore store;

    /** 时钟。 */
    private final Clock clock;

    /**
     * 构造投递器。
     *
     * @param store 发件箱存储；不可为 {@code null}
     * @param clock 时钟；不可为 {@code null}
     */
    public OutboxDispatcher(OutboxStore store, Clock clock) {
        if (store == null) {
            throw new IllegalArgumentException("发件箱存储不能为空");
        }
        if (clock == null) {
            throw new IllegalArgumentException("时钟不能为空");
        }
        this.store = store;
        this.clock = clock;
    }

    /**
     * 推送一批待发送事件。
     *
     * @param publisher 推送动作；抛异常即视为该条失败
     * @param limit     本批最多处理条数
     * @return 本次投递报告
     */
    public DispatchReport dispatch(java.util.function.Consumer<OutboxEvent> publisher, int limit) {
        if (publisher == null) {
            throw new IllegalArgumentException("推送动作不能为空");
        }
        if (limit <= 0) {
            throw new IllegalArgumentException("批量上限必须为正: " + limit);
        }
        List<OutboxEvent> pending = store.pending(limit);
        int sent = 0;
        int failed = 0;
        for (OutboxEvent event : pending) {
            try {
                publisher.accept(event);
                store.markSent(event.eventId(), Instant.now(clock));
                sent++;
            } catch (RuntimeException failure) {
                // 失败只计次，不丢事件：下一轮扫描还会取到它。
                store.markFailedAttempt(event.eventId());
                failed++;
            }
        }
        return new DispatchReport(sent, failed, pending.size());
    }

    /**
     * 投递报告。
     *
     * @param sent    成功条数
     * @param failed  失败条数
     * @param scanned 本轮扫描条数
     */
    public record DispatchReport(int sent, int failed, int scanned) {

        /**
         * 是否全部成功。
         *
         * @return 无失败返回 {@code true}
         */
        public boolean allSent() {
            return failed == 0;
        }
    }
}
