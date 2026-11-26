package io.github.itaudio.agentplatform.adapter.message.memory;

import io.github.itaudio.agentplatform.spec.PortImplementationIds;
import io.github.itaudio.agentplatform.spi.message.MessageBusPort;
import io.github.itaudio.agentplatform.spi.message.MessageEnvelope;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * 内存消息总线 —— 消息总线的<b>降级实现</b>。
 *
 * <p><b>它是降级实现，不是「开发用的玩具」</b>：
 * spec 要求「每个端口 SHALL 至少提供一个降级实现」，
 * 依赖不可用时平台 SHALL 使用降级实现而非直接失败。
 * 本类承担的正是这一角色 ——
 * 消息中间件不可用时，服务仍能收发消息，代价是消息不持久。
 *
 * <p><b>降级事实必须显式可见</b>：
 * {@link #capability()} 如实声明 {@code transactional = "false"}、
 * {@code durable = "false"}、{@code degraded = "true"} ——
 * 装配期据此知道「当前装配的是降级实现」，
 * 装配快照据此记录降级事实，降级因此<b>不静默</b>。
 *
 * <p><b>事务性发布的降级语义</b>：
 * 本实现<b>不提供</b>事务性投递，
 * {@link #publishTransactional(MessageEnvelope, Runnable)} 因此退化为
 * 「消息先落地 + 本地提交回调照常执行」的本地提交语义，
 * <b>不抛异常</b> —— 降级路径若自己抛异常，降级就没有意义了。
 *
 * <p><b>为什么用并发容器</b>：
 * 消息总线天然被多线程访问（多个发布者 + 多个消费者），
 * 而普通 {@link java.util.LinkedHashMap} 与 {@link ArrayDeque} 在并发写下
 * 可能损坏内部结构（{@code ArrayDeque} 在扩容时甚至可能丢元素）。
 * 降级实现虽然功能受限，但<b>数据结构损坏</b>不属于「可接受的降级」——
 * 那会让服务在降级期间出现随机的数据丢失，且极难排查。
 *
 * <p><b>取走即消费</b>：
 * 订阅以 {@code pollFirst} 取走消息，消息随即离开队列 ——
 * 后续订阅不会再次取到它。这与端口契约规定的消费语义一致。
 *
 * <p><b>零第三方依赖</b>：只用 JDK 类型与 spi 契约。
 */
public final class InMemoryMessageBus implements MessageBusPort {

    /** 实现标识。 */
    public static final String IMPLEMENTATION_ID = PortImplementationIds.MESSAGE_BUS_IN_MEMORY;

    /** 端口标识。 */
    public static final String PORT_ID = "message.bus";

    /** 主题标识 → 该主题的待消费消息队列。 */
    private final ConcurrentMap<String, Deque<MessageEnvelope>> queues = new ConcurrentHashMap<>();

    @Override
    public void publish(MessageEnvelope envelope) {
        if (envelope == null) {
            throw new IllegalArgumentException("待发布的消息不能为空");
        }
        Deque<MessageEnvelope> queue = queueOf(envelope.topic());
        // 队列本身必须同步访问 ——
        // {@code ConcurrentHashMap} 只保证「取到队列」这一步是安全的，
        // 而 {@code ArrayDeque.addLast} 在扩容与并发写入下会损坏结构、丢消息。
        synchronized (queue) {
            queue.addLast(envelope);
        }
    }

    @Override
    public void publishTransactional(MessageEnvelope envelope, Runnable localCommit) {
        if (envelope == null) {
            throw new IllegalArgumentException("待发布的消息不能为空");
        }
        if (localCommit == null) {
            throw new IllegalArgumentException("本地提交回调不能为空");
        }
        // 降级语义：消息先落地，再执行本地提交 ——
        // 与「支持事务的实现」在可观察行为上一致（消息不会丢），
        // 差别只在「消息与本地事务是否原子」这一点上，
        // 而那正是 capability() 声明 transactional=false 的含义。
        publish(envelope);
        localCommit.run();
    }

    @Override
    public List<MessageEnvelope> poll(String topic, int max, Duration timeout) {
        if (topic == null || topic.isBlank()) {
            throw new IllegalArgumentException("消息主题不能为空");
        }
        if (max <= 0) {
            throw new IllegalArgumentException("返回条数上限必须为正整数，实际取值: " + max);
        }
        if (timeout == null) {
            throw new IllegalArgumentException("等待时长不能为空");
        }
        Deque<MessageEnvelope> queue = queues.get(topic);
        if (queue == null || queue.isEmpty()) {
            // 没有消息时立刻返回空列表 ——
            // 内存实现没有「等待新消息到达」的机制，
            // 阻塞等待只会白白占用调用方线程。
            return List.of();
        }
        List<MessageEnvelope> messages = new ArrayList<>(Math.min(max, queue.size()));
        synchronized (queue) {
            for (int index = 0; index < max && !queue.isEmpty(); index++) {
                messages.add(queue.pollFirst());
            }
        }
        return List.copyOf(messages);
    }

    @Override
    public PortCapability capability() {
        return new PortCapability(Map.of(
                TRANSACTIONAL, "false",
                SUPPORTS_EXPIRATION, "false",
                SUPPORTS_PARTITION_KEY, "false",
                DURABLE, "false",
                DEGRADED, "true"));
    }

    /**
     * 返回指定主题的消息队列 —— 不存在时创建。
     *
     * @param topic 主题标识
     * @return 该主题的消息队列
     */
    private Deque<MessageEnvelope> queueOf(String topic) {
        return queues.computeIfAbsent(topic, ignored -> new ArrayDeque<>());
    }
}
