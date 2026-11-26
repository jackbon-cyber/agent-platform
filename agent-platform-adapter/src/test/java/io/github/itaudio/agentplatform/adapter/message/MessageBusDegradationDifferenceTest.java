package io.github.itaudio.agentplatform.adapter.message;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.adapter.message.file.FileMessageBus;
import io.github.itaudio.agentplatform.adapter.message.memory.InMemoryMessageBus;
import io.github.itaudio.agentplatform.spi.message.MessageBusPort;
import io.github.itaudio.agentplatform.spi.message.MessageEnvelope;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 消息总线<b>降级实现与非降级实现的可观察差异</b>的守护。
 *
 * <p><b>为什么单独用一条测试守「两者不同」</b>：
 * 契约测试保证「每个实现都满足契约」，但它<b>不保证</b>
 * 「降级实现与非降级实现确实不同」——
 * 若两者能力声明完全一样，
 * 装配期就分不出当前装配的是降级实现还是生产实现，
 * 「降级必须显式可见」这条 spec 要求随之落空。
 * 因此本测试从<b>能力声明</b>这一可观察维度断言两者的差异，
 * 且断言不依赖实现类名 ——
 * 只依据 {@link MessageBusPort#capability()} 的取值。
 *
 * <p><b>为什么持久化能力是差异的关键维度</b>：
 * 降级实现的消息随进程退出而丢失，生产实现的不会。
 * 这正是「降级 vs 非降级」在消息总线上的实质差别，
 * 也是 {@code durable} 这一维度存在的唯一理由。
 */
class MessageBusDegradationDifferenceTest {

    /** 契约断言使用的等待时长。 */
    private static final Duration POLL_TIMEOUT = Duration.ofSeconds(2);

    /** 契约断言使用的主题标识。 */
    private static final String TOPIC = "degradation.topic";

    @Test
    @DisplayName("降级 实现声明自己是降级实现，生产实现不声明 —— 装配期据此区分")
    void degradationFlagDistinguishesDegradedFromProductionImplementations() {
        String degradedFlag = degradationFlagOf(new InMemoryMessageBus());
        String productionFlag = degradationFlagOf(new FileMessageBus(Path.of("target", "unused")));

        assertThat(degradedFlag)
                .as("降级实现必须声明自己是降级实现")
                .isEqualTo("true");
        assertThat(productionFlag)
                .as("生产实现不得声明自己是降级实现 —— 否则降级事实被抹掉")
                .isEqualTo("false");
    }

    @Test
    @DisplayName("降级 降级实现不声明持久化，生产实现声明持久化 —— 二者不得自相矛盾")
    void degradationAndDurabilityFlagsAreConsistentAcrossImplementations() {
        String degradedDurability = durabilityOf(new InMemoryMessageBus());
        String productionDurability = durabilityOf(new FileMessageBus(Path.of("target", "unused")));

        assertThat(degradedDurability)
                .as("内存实现的消息随进程退出而丢失 —— 降级实现不得声明持久化")
                .isEqualTo("false");
        assertThat(productionDurability)
                .as("文件实现的消息落盘 —— 生产实现必须声明持久化")
                .isEqualTo("true");
    }

    @Test
    @DisplayName("降级 文件实现的消息在进程重启后仍可读 —— 生产实现的实质特征")
    void fileMessageBusKeepsMessagesAcrossInstances(@TempDir Path messagesRoot) {
        MessageBusPort publisher = new FileMessageBus(messagesRoot);
        publisher.publish(envelope("跨实例消息"));

        // 换一个实例 —— 模拟「进程重启后重新装配」。
        MessageBusPort reader = new FileMessageBus(messagesRoot);
        List<MessageEnvelope> received = reader.poll(TOPIC, 10, POLL_TIMEOUT);

        assertThat(received)
                .as("文件实现的消息必须跨实例可读 —— 这正是它与降级实现的实质差别")
                .hasSize(1);
        assertThat(received.get(0).samePayload(envelope("跨实例消息")))
                .as("载荷必须按内容比较")
                .isTrue();
    }

    @Test
    @DisplayName("降级 文件实现取走消息后即消费 —— 换实例也不重复投递")
    void fileMessageBusConsumesMessagesAfterPolling(@TempDir Path messagesRoot) {
        MessageBusPort publisher = new FileMessageBus(messagesRoot);
        publisher.publish(envelope("只应投递一次"));

        MessageBusPort reader = new FileMessageBus(messagesRoot);
        assertThat(reader.poll(TOPIC, 10, POLL_TIMEOUT))
                .as("首次订阅必须取到消息")
                .hasSize(1);

        // 换一个实例再取 —— 模拟「消费后进程重启」。
        // 消息已被标记为已消费，因此不得再次投递。
        MessageBusPort readerAfterRestart = new FileMessageBus(messagesRoot);
        assertThat(readerAfterRestart.poll(TOPIC, 10, POLL_TIMEOUT))
                .as("已消费的消息不得再次投递 —— 取走即消费")
                .isEmpty();
    }

    @Test
    @DisplayName("降级 内存实现的消息随实例消亡 —— 降级实现的实质代价")
    void inMemoryMessageBusLosesMessagesWithTheInstance() {
        MessageBusPort publisher = new InMemoryMessageBus();
        publisher.publish(envelope("随进程消亡的消息"));

        MessageBusPort reader = new InMemoryMessageBus();
        List<MessageEnvelope> received = reader.poll(TOPIC, 10, POLL_TIMEOUT);

        assertThat(received)
                .as("内存实现不跨实例保留消息 —— 降级实现的代价必须如实可见")
                .isEmpty();
    }

    @Test
    @DisplayName("降级 两个实现都不支持事务性投递 —— 能力声明必须如实，不得谎称")
    void neitherImplementationClaimsTransactionalDelivery() {
        assertThat(transactionalOf(new InMemoryMessageBus()))
                .as("内存实现不提供事务性投递 —— 必须声明 false")
                .isEqualTo("false");
        assertThat(transactionalOf(new FileMessageBus(Path.of("target", "unused"))))
                .as("文件实现不提供跨资源事务性投递 —— 必须声明 false")
                .isEqualTo("false");
    }

    /**
     * 读取实现声明的降级标记。
     *
     * @param bus 被测实现
     * @return 降级标记取值；未声明时返回 {@code null}
     */
    private static String degradationFlagOf(MessageBusPort bus) {
        return bus.capability().attribute(MessageBusPort.DEGRADED).orElse(null);
    }

    /**
     * 读取实现声明的持久化标记。
     *
     * @param bus 被测实现
     * @return 持久化标记取值；未声明时返回 {@code null}
     */
    private static String durabilityOf(MessageBusPort bus) {
        return bus.capability().attribute(MessageBusPort.DURABLE).orElse(null);
    }

    /**
     * 读取实现声明的事务性标记。
     *
     * @param bus 被测实现
     * @return 事务性标记取值；未声明时返回 {@code null}
     */
    private static String transactionalOf(MessageBusPort bus) {
        return bus.capability().attribute(MessageBusPort.TRANSACTIONAL).orElse(null);
    }

    /**
     * 构造一条测试用消息信封。
     *
     * @param payload 载荷文本
     * @return 消息信封
     */
    private static MessageEnvelope envelope(String payload) {
        return new MessageEnvelope(
                TOPIC,
                "tag",
                "key",
                payload.getBytes(StandardCharsets.UTF_8),
                "trace",
                "tenant");
    }
}
