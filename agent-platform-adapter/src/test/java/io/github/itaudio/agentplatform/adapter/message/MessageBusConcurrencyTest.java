package io.github.itaudio.agentplatform.adapter.message;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.adapter.message.file.FileMessageBus;
import io.github.itaudio.agentplatform.adapter.message.memory.InMemoryMessageBus;
import io.github.itaudio.agentplatform.spi.message.MessageBusPort;
import io.github.itaudio.agentplatform.spi.message.MessageEnvelope;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 消息总线的<b>并发发布</b>守护。
 *
 * <p><b>为什么这条必须存在</b>：
 * 消息总线天然被多线程访问 ——
 * 多个业务线程发布消息，多个消费者线程订阅消息。
 * 若实现的内部容器不是线程安全的，
 * 轻则消息丢失，重则数据结构损坏（{@code ArrayDeque} 扩容时可能丢元素）。
 * 这类缺陷在单线程测试里<b>完全看不出来</b>，
 * 却在生产的并发流量下随机出现，且极难排查 ——
 * 因此必须有并发用例把它钉住。
 *
 * <p><b>断言口径</b>：并发发布 N 条消息后，
 * 订阅结果的消息总数必须正好是 N ——
 * 少一条即意味着消息在并发下丢失。
 */
class MessageBusConcurrencyTest {

    /** 并发发布的线程数。 */
    private static final int PUBLISHER_COUNT = 8;

    /** 每个发布者发布的消息条数。 */
    private static final int MESSAGES_PER_PUBLISHER = 50;

    /** 订阅等待时长。 */
    private static final Duration POLL_TIMEOUT = Duration.ofSeconds(10);

    /** 契约断言使用的主题标识。 */
    private static final String TOPIC = "concurrency.topic";

    @Test
    @DisplayName("并发 内存实现并发发布不丢消息")
    void inMemoryMessageBusDoesNotLoseMessagesUnderConcurrentPublish() {
        MessageBusPort bus = new InMemoryMessageBus();

        int total = publishConcurrently(bus);

        assertThat(bus.poll(TOPIC, total, POLL_TIMEOUT))
                .as("并发发布的消息不得丢失 —— 少一条即说明内部容器不是线程安全的")
                .hasSize(total);
    }

    @Test
    @DisplayName("并发 文件实现并发发布不丢消息")
    void fileMessageBusDoesNotLoseMessagesUnderConcurrentPublish(@TempDir Path messagesRoot) {
        MessageBusPort bus = new FileMessageBus(messagesRoot);

        int total = publishConcurrently(bus);

        List<MessageEnvelope> received = new ArrayList<>();
        int remaining = total;
        while (remaining > 0) {
            List<MessageEnvelope> batch = bus.poll(TOPIC, remaining, POLL_TIMEOUT);
            if (batch.isEmpty()) {
                break;
            }
            received.addAll(batch);
            remaining -= batch.size();
        }
        assertThat(received)
                .as("并发发布的消息不得丢失 —— 文件名序号必须唯一，否则后写覆盖先写")
                .hasSize(total);
        assertThat(bus.poll(TOPIC, total, POLL_TIMEOUT))
                .as("已消费的消息不得再次返回 —— 取走即消费")
                .isEmpty();
    }

    /**
     * 并发发布若干条消息并返回总条数。
     *
     * @param bus 被测实现
     * @return 发布的总消息条数
     */
    private static int publishConcurrently(MessageBusPort bus) {
        AtomicInteger published = new AtomicInteger();
        CountDownLatch startSignal = new CountDownLatch(1);
        CountDownLatch finishedSignal = new CountDownLatch(PUBLISHER_COUNT);
        // 显式指定线程数与有界队列 ——
        // {@code Executors.newFixedThreadPool} 用的是无界队列，
        // 任务堆积时不会拒绝也不会报错，只会让内存无限增长。
        ThreadPoolExecutor executor = new ThreadPoolExecutor(
                PUBLISHER_COUNT,
                PUBLISHER_COUNT,
                0L,
                TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(PUBLISHER_COUNT * 2),
                new ThreadPoolExecutor.AbortPolicy());
        try {
            for (int publisher = 0; publisher < PUBLISHER_COUNT; publisher++) {
                int publisherId = publisher;
                executor.execute(() -> {
                    try {
                        startSignal.await();
                        for (int index = 0; index < MESSAGES_PER_PUBLISHER; index++) {
                            bus.publish(new MessageEnvelope(
                                    TOPIC,
                                    "tag",
                                    publisherId + "-" + index,
                                    ("消息-" + publisherId + "-" + index)
                                            .getBytes(StandardCharsets.UTF_8),
                                    "trace",
                                    "tenant"));
                            published.incrementAndGet();
                        }
                    } catch (InterruptedException exception) {
                        Thread.currentThread().interrupt();
                    } finally {
                        finishedSignal.countDown();
                    }
                });
            }
            startSignal.countDown();
            assertThat(finishedSignal.await(30, TimeUnit.SECONDS))
                    .as("并发发布必须在超时前完成")
                    .isTrue();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("并发发布被中断", exception);
        } finally {
            executor.shutdownNow();
        }
        return published.get();
    }
}
