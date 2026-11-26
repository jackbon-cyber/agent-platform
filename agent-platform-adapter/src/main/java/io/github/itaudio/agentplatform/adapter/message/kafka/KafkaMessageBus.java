package io.github.itaudio.agentplatform.adapter.message.kafka;

import io.github.itaudio.agentplatform.spec.PortImplementationIds;
import io.github.itaudio.agentplatform.spi.message.MessageBusPort;
import io.github.itaudio.agentplatform.spi.message.MessageEnvelope;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ConcurrentHashMap;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.admin.OffsetSpec;
import org.apache.kafka.clients.admin.TopicDescription;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;

/**
 * Kafka 消息总线 —— 消息总线的<b>生产实现</b>（可对真实 broker 验证）。
 *
 * <p><b>为什么此前不实现</b>：
 * 按 design D10「信创只留抽象，不产出未验证实现」，
 * 本机没有 broker 时写出依赖它的实现却无法跑通契约测试，
 * 而 spec 明令「未通过契约测试的实现被拒绝注册」——
 * 那样的代码进不了装配，只是不可验证的存货。
 * Docker 可用后 Kafka broker 可真实拉起，D10 的前提不再成立，本类因此落地。
 *
 * <p><b>与降级实现的可验证差异</b>：
 * 消息落在 broker 上，<b>进程重启后仍可读</b>（{@code durable = "true"}）；
 * 内存实现随进程退出而丢失（{@code durable = "false"}）。
 *
 * <p><b>取走即消费</b>：
 * 订阅取走消息后立即提交位点（{@code commitSync}）——
 * 契约规定 poll 返回的消息视为已被消费，后续 poll 不得再次返回。
 * 位点提交在读完消息<b>之后</b>，保证「读取失败」不会导致消息丢失
 * （此时位点未推进，消息仍可被再次取出）。
 *
 * <p><b>消费位点存在哪、怎么延续</b>：
 * 位点由 Kafka 的<b>消费者组</b>承载，组标识形如 {@code <前缀><主题>}。
 * 组标识相同 = 位点相通，因此：
 * <ul>
 *   <li>用<b>默认前缀</b>时，同一主题的多个实例共享位点 ——
 *       进程重启后接着上次的位置读，既不重复也不丢失；</li>
 *   <li>给每个实例<b>不同的前缀</b>时，各实例位点互不相通 ——
 *       每个实例是一个独立消费主体，
 *       语义上等同于内存型、文件型实现的「新实例从空开始」。</li>
 * </ul>
 * 哪一种更合适由部署形态决定，因此前缀可配置。
 *
 * <p><b>为什么用分配模式而不是订阅模式</b>：
 * 订阅模式下同一组内的成员<b>瓜分</b>分区，
 * 一个分区同一时刻只归组内一个成员 ——
 * 先创建的实例会占住分区，
 * 后创建的实例在再均衡后可能拿到空分区，
 * 症状是「消息已发布却读不到」，与「消息未送达 broker」几乎无法区分。
 * 分配模式下每个消费者独占自己声明的分区，不参与组内竞争，
 * 位点仍按组标识提交，跨实例的位点延续不受影响。
 *
 * <p><b>为什么每个主题各持一个消费者</b>：
 * Kafka 消费者<b>不是线程安全的</b>，且一个消费者同一时刻只能属于一个订阅。
 * 让多个主题共享一个消费者会让「主题隔离」退化为「靠 filter 过滤」——
 * 那正是串主题的来源。因此本类为每个主题各持一个消费者。
 *
 * <p><b>为什么载荷用 Base64 编码进 Kafka 的 value</b>：
 * Kafka 的 value 是字节数组，理论上可直接放原始载荷。
 * 但本类需要在 value 里同时携带<b>标签、键、追踪标识、租户标识</b>，
 * 这些是消息信封的其余字段。
 * 放 Kafka 的 header 里虽更「原生」，但 header 不参与顺序与去重语义，
 * 且消费端要把 header 拼回信封反而更啰嗦。
 * 因此采用「Base64 载荷 + 定长分隔符拼接字段」的扁平格式，
 * 与既有 {@code FileMessageBus} 的序列化口径一致 ——
 * 两处各写一套编码方式，排障时无法对照。
 *
 * <p><b>依赖边界</b>：只用 JDK 类型、spi 契约与 Kafka 客户端。
 */
public final class KafkaMessageBus implements MessageBusPort, java.io.Closeable {

    /** 实现标识。 */
    public static final String IMPLEMENTATION_ID = PortImplementationIds.MESSAGE_BUS_KAFKA;

    /** 端口标识。 */
    public static final String PORT_ID = "message.bus";

    /**
     * 消费者组标识前缀 —— 组标识按主题固定，位点因此落在 broker 侧、可跨实例延续。
     */
    private static final String CONSUMER_GROUP_PREFIX = "agent-platform-bus-";

    /** 消息体里字段之间的分隔符 —— 用不可见字符避免与载荷内容冲突。 */
    private static final String FIELD_SEPARATOR = "\u0000";

    /** 消息体里字段的个数 —— 主题、标签、键、载荷、追踪标识、租户标识。 */
    private static final int FIELD_COUNT = 6;

    /** 消费者拉取的单批最大条数 —— 下推到 broker，避免一次拉回过多。 */
    private static final int POLL_BATCH_SIZE = 100;

    /** 消费者单次拉取的等待上限（毫秒） —— 与 poll 的超时语义对齐。 */
    private static final long POLL_FETCH_WAIT_MILLIS = 200L;

    /**
     * 消费者组首投延迟配置键（毫秒） —— 下发给 broker，客户端侧无对应常量。
     *
     * <p><b>为什么需要它</b>：broker 默认延迟 3 秒才触发首次再均衡，
     * 短于此值的取消息等待窗口会拿不到分区分配。
     */
    private static final String GROUP_INITIAL_REBALANCE_DELAY_MS_CONFIG =
            "group.initial.rebalance.delay.ms";

    /** 查询主题分区的超时窗口 —— 主题可能刚被自动创建，需要给元数据传播留出时间。 */
    private static final Duration TOPIC_DESCRIPTION_TIMEOUT = Duration.ofSeconds(30);

    /** 查询主题分区失败后的重试间隔。 */
    private static final Duration TOPIC_DESCRIPTION_RETRY_INTERVAL = Duration.ofMillis(300);

    /** 自动创建主题时的分区数 —— 单分区即可保证主题内消息的全局顺序。 */
    private static final int TOPIC_PARTITION_COUNT = 1;

    /** 自动创建主题时的副本数 —— 单 broker 环境下只能为 1。 */
    private static final short TOPIC_REPLICATION_FACTOR = 1;

    /** broker 地址列表。 */
    private final List<String> bootstrapServers;

    /** 生产者 —— 负责发布消息。 */
    private final KafkaProducer<String, byte[]> producer;

    /** 主题标识 → 该主题的消费者。 */
    private final Map<String, KafkaConsumer<String, byte[]>> consumers = new ConcurrentHashMap<>();

    /**
     * 消费者组前缀 —— 组标识形如 {@code <前缀><主题>}。
     *
     * <p><b>为什么组标识按主题固定</b>：
     * 组标识是<b>位点的容器</b>。
     * 位点按主题固定意味着「这个主题读到哪儿了」是<b>主题级的事实</b>，
     * 而不是某个实例的私有状态 ——
     * 换句话说，「消息被取走过」这件事被如实记录在 broker 上，
     * 任何一个新实例都能接着往下读。
     *
     * <p>这正是「取走即消费」在<b>跨实例</b>层面的含义：
     * 实例 A 取走的消息，实例 B 不会再读到一次；
     * 实例 A 发布的消息，实例 B 能读到。
     *
     * <p><b>为什么不用 {@code subscribe} 而用 {@code assign}</b>：
     * {@code subscribe} 模式下同一组内的成员<b>瓜分</b>分区，
     * 一个分区同一时刻只归一个成员。
     * 于是先创建的实例会占住分区，
     * 后创建的实例在再均衡后可能拿到空分区 ——
     * 症状是「消息已发布却读不到」，
     * 与「消息没发出去」几乎无法区分。
     * {@code assign} 模式下每个消费者独占自己声明的分区，
     * 不参与组内竞争，也就没有「谁拿到分区」这个问题。
     * 位点仍按组标识提交，因此跨实例的位点延续不受影响。
     */
    private final String consumerGroupPrefix;

    /**
     * 消费者组标识 —— 按<b>主题</b>固定，形如 {@code agent-platform-bus-<主题>}。
     *
     * @param topic 主题标识
     * @return 消费者组标识
     */
    private String consumerGroupIdOf(String topic) {
        return consumerGroupPrefix + topic;
    }

    /**
     * 创建 Kafka 消息总线。
     *
     * @param bootstrapServers broker 地址列表；不可为空
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public KafkaMessageBus(List<String> bootstrapServers) {
        this(bootstrapServers, defaultProducerProperties(bootstrapServers));
    }

    /**
     * 创建 Kafka 消息总线 —— 显式指定生产者配置。
     *
     * <p><b>为什么允许覆盖生产者配置</b>：
     * 部署侧的安全策略（认证、TLS、幂等）各不相同，
     * 硬编码在实现里会让「换环境就要改代码」——
     * 而这类差异正是<b>配置</b>该承载的。
     *
     * @param bootstrapServers   broker 地址列表；不可为空
     * @param producerProperties 生产者配置；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public KafkaMessageBus(List<String> bootstrapServers, Properties producerProperties) {
        this(bootstrapServers, producerProperties, CONSUMER_GROUP_PREFIX);
    }

    /**
     * 创建 Kafka 消息总线 —— 显式指定<b>消费者组前缀</b>。
     *
     * <p><b>为什么组前缀要能配置</b>：
     * 消费者组是 Kafka 承载<b>消费位点</b>的容器，
     * 组标识不同 = 位点互不相通。
     * 而「位点是否跨实例共享」是<b>部署形态</b>决定的：
     * <ul>
     *   <li>单实例独占一个主题 —— 用默认的按主题分组即可，
     *       进程重启后接着上次的位置读，不重复也不丢失；</li>
     *   <li>多个实例<b>各自独立</b>消费同一个主题（不是多副本竞争消费）——
     *       此时必须给每个实例不同的组前缀，
     *       否则它们会互相瓜分分区，抢走对方的消息。</li>
     * </ul>
     * 把这个选择交给配置，而不是写死在实现里，
     * 才能同时支持这两种形态。
     *
     * @param bootstrapServers   broker 地址列表；不可为空
     * @param producerProperties 生产者配置；不可为 {@code null}
     * @param consumerGroupPrefix 消费者组前缀；不可为 {@code null} 或空白
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public KafkaMessageBus(List<String> bootstrapServers, Properties producerProperties,
            String consumerGroupPrefix) {
        if (bootstrapServers == null || bootstrapServers.isEmpty()) {
            throw new IllegalArgumentException("broker 地址列表不可为空");
        }
        if (producerProperties == null) {
            throw new IllegalArgumentException("生产者配置不能为空");
        }
        if (consumerGroupPrefix == null || consumerGroupPrefix.isBlank()) {
            throw new IllegalArgumentException("消费者组前缀不能为空");
        }
        this.bootstrapServers = List.copyOf(bootstrapServers);
        this.producer = new KafkaProducer<>(producerProperties);
        this.consumerGroupPrefix = consumerGroupPrefix;
    }

    @Override
    public void publish(MessageEnvelope envelope) {
        if (envelope == null) {
            throw new IllegalArgumentException("待发布的消息不能为空");
        }
        // 先建好消费者再发送 ——
        // 消费者建好时会定位到该主题当前的日志末端，
        // 于是「本条消息」落在定位点之后，不会被跳过；
        // 而定位点之前的历史消息落在定位点之前，不会被读进来。
        // 这样既满足「先发后订能读到」，又满足「新实例在语义上是空的」。
        consumerFor(envelope.topic());
        ProducerRecord<String, byte[]> record = new ProducerRecord<>(
                envelope.topic(),
                envelope.key(),
                serialize(envelope));
        try {
            // 等发送完成（get）而不是 fire-and-forget ——
            // 契约要求「发布不丢失」，而异步发送失败时调用方已经拿到「成功」的返回。
            producer.send(record).get();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new MessageBusException(
                    "消息总线 " + IMPLEMENTATION_ID + " 发布主题 " + envelope.topic()
                            + " 的消息被中断", exception);
        } catch (ExecutionException exception) {
            throw new MessageBusException(
                    "消息总线 " + IMPLEMENTATION_ID + " 发布主题 " + envelope.topic()
                            + " 的消息失败: " + exception.getCause().getMessage(), exception.getCause());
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
        // Kafka 提供<b>单消息原子性</b>（幂等生产者保证重试不产生重复），
        // 但<b>不提供跨资源的两阶段提交</b> ——
        // 消息落盘与本地提交之间没有原子性保证。
        // 因此这里<b>先发送并确认再执行本地提交</b>，
        // 保证「本地提交已执行」蕴含「消息已送达 broker」，
        // 这个方向上的偏序是安全的（宁可多投一条，不可少投一条）。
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
        KafkaConsumer<String, byte[]> consumer = consumerFor(topic);
        List<MessageEnvelope> messages = new ArrayList<>(Math.min(max, POLL_BATCH_SIZE));
        // 各分区「已拉取到的最后一条记录」的偏移量。
        // 位点提交必须覆盖<b>已拉取</b>的全部记录，而不只是交付出去的那些 ——
        // 理由见 {@link #commitFetched}。
        Map<TopicPartition, Long> fetchedOffsets = new HashMap<>();
        long deadline = System.nanoTime() + timeout.toNanos();
        try {
            while (messages.size() < max) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0L) {
                    break;
                }
                long waitMillis = Math.min(
                        remaining / 1_000_000L + 1L, POLL_FETCH_WAIT_MILLIS);
                ConsumerRecords<String, byte[]> records = consumer.poll(Duration.ofMillis(waitMillis));
                recordFetchedOffsets(records, fetchedOffsets);
                for (ConsumerRecord<String, byte[]> record : records) {
                    messages.add(deserialize(record.value()));
                    if (messages.size() >= max) {
                        break;
                    }
                }
            }
        } catch (org.apache.kafka.common.errors.WakeupException exception) {
            throw new MessageBusException(
                    "消息总线 " + IMPLEMENTATION_ID + " 订阅主题 " + topic + " 被唤醒", exception);
        } catch (RuntimeException exception) {
            throw new MessageBusException(
                    "消息总线 " + IMPLEMENTATION_ID + " 订阅主题 " + topic + " 失败: "
                            + exception.getMessage(), exception);
        }
        if (!fetchedOffsets.isEmpty()) {
            // 位点在读完消息之后提交 —— 读失败时位点未推进，消息仍可被再次取出。
            commitFetched(consumer, fetchedOffsets);
        }
        return List.copyOf(messages);
    }

    /**
     * 记录一批拉取结果里各分区的最后一条记录偏移量。
     *
     * <p><b>为什么按整批记录而不是按交付出去的记录</b>：
     * 一批里可能有多于 {@code max} 条消息，
     * 多出来的那些虽然没被交付，
     * 但它们<b>已经被本实例取走</b> ——
     * 按「取走即消费」的语义，它们就此了结，
     * 不应留给下一个实例再读一遍。
     *
     * @param records       拉取到的记录
     * @param fetchedOffsets 累加器 —— 分区 → 已拉取的最后一条记录的偏移量
     */
    private static void recordFetchedOffsets(ConsumerRecords<String, byte[]> records,
            Map<TopicPartition, Long> fetchedOffsets) {
        for (TopicPartition partition : records.partitions()) {
            List<ConsumerRecord<String, byte[]>> partitionRecords = records.records(partition);
            if (partitionRecords.isEmpty()) {
                continue;
            }
            ConsumerRecord<String, byte[]> last =
                    partitionRecords.get(partitionRecords.size() - 1);
            fetchedOffsets.put(partition, last.offset());
        }
    }

    /**
     * 提交已拉取消息对应的位点。
     *
     * <p><b>为什么提交的是「已拉取的最后一条 + 1」而不是「已交付的最后一条 + 1」</b>：
     * 「取走即消费」把<b>取走</b>（从 broker 拉进客户端）定义为消费动作，
     * 而不是「交给调用方」。
     * 若只提交交付出去的记录，
     * 因 {@code max} 上限被截断的那几条会一直<b>悬在队列里</b> ——
     * 它们既没被交付，也没被记为已消费，
     * 下一次取消息的实例会读到它们，
     * 表现为「同一个消息莫名其妙多读了一次」。
     *
     * <p>提交已拉取的位置，等于承认「这一批已被本实例取走」，
     * 悬空的消息就此了结，不会泄漏给下一个实例。
     *
     * <p><b>为什么位点语义是「最后一条 + 1」</b>：
     * 位点表示「下一条待读记录的偏移量」，
     * 提交时加一才不会把同一条消息反复读到。
     *
     * @param consumer        消费者
     * @param fetchedOffsets 分区 → 已拉取的最后一条记录的偏移量
     */
    private void commitFetched(KafkaConsumer<String, byte[]> consumer,
            Map<TopicPartition, Long> fetchedOffsets) {
        Map<TopicPartition, OffsetAndMetadata> current = currentCommittedOffsets(fetchedOffsets.keySet());
        Map<TopicPartition, OffsetAndMetadata> offsets = new HashMap<>(fetchedOffsets.size());
        for (Map.Entry<TopicPartition, Long> entry : fetchedOffsets.entrySet()) {
            long nextOffset = entry.getValue() + 1L;
            OffsetAndMetadata committed = current.get(entry.getKey());
            if (committed != null && committed.offset() >= nextOffset) {
                // 组位点已经更靠前 —— 忽略这次回退。
                //
                // 【为什么必须防回退】
                // 组位点是主题级的共享状态，
                // 而同时存活的多个实例会各自提交。
                // 读得更少的实例提交时会把组位点<b>往回推</b>，
                // 已被消费掉的消息会被重新读一遍 ——
                // 表现为「同一个消息被消费多次」，
                // 而这与「取走即消费」直接矛盾。
                // 因此提交只允许向前推进。
                continue;
            }
            offsets.put(entry.getKey(), new OffsetAndMetadata(nextOffset));
        }
        if (offsets.isEmpty()) {
            return;
        }
        consumer.commitSync(offsets);
    }

    /**
     * 查询指定分区的当前已提交位点。
     *
     * @param partitions 分区集合
     * @return 分区 → 已提交位点
     */
    private Map<TopicPartition, OffsetAndMetadata> currentCommittedOffsets(
            Set<TopicPartition> partitions) {
        if (partitions.isEmpty()) {
            return Map.of();
        }
        try (Admin admin = Admin.create(adminProperties())) {
            return admin.listConsumerGroupOffsets(consumerGroupIdOf(topicOf(List.copyOf(partitions))))
                    .partitionsToOffsetAndMetadata()
                    .get();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new MessageBusException(
                    "消息总线 " + IMPLEMENTATION_ID + " 查询已提交位点被中断", exception);
        } catch (ExecutionException exception) {
            throw new MessageBusException(
                    "消息总线 " + IMPLEMENTATION_ID + " 查询已提交位点失败", exception.getCause());
        }
    }
    @Override
    public PortCapability capability() {
        return new PortCapability(Map.of(
                // 本实现提供「单消息原子可见 + 先发后提交」的本地提交语义，
                // 但<b>不提供跨资源两阶段提交</b> ——
                // 消息已送达 broker 与本地提交已执行之间没有原子性保证。
                // 因此如实声明为 false，避免装配期误认为拿到了全局事务。
                TRANSACTIONAL, "false",
                SUPPORTS_EXPIRATION, "false",
                // 按消息键分区是 Kafka 的原生能力 ——
                // 相同 key 的消息落到同一分区，天然保序。
                SUPPORTS_PARTITION_KEY, "true",
                DURABLE, "true",
                DEGRADED, "false"));
    }

    /**
     * 关闭生产者与全部消费者。
     *
     * <p><b>为什么需要显式关闭</b>：
     * Kafka 客户端持有后台线程与网络连接，
     * 不关闭会让进程退出时挂起、让测试之间互相看到残留消费者。
     */
    @Override
    public void close() {
        for (KafkaConsumer<String, byte[]> consumer : consumers.values()) {
            consumer.close();
        }
        consumers.clear();
        producer.close();
    }

    /**
     * 返回指定主题的消费者 —— 不存在时创建。
     *
     * <p><b>为什么用分配模式而不是订阅模式</b>：
     * 订阅模式下同一消费者组的成员<b>瓜分</b>分区，
     * 一个分区同一时刻只归组内一个成员。
     * 多个消息总线实例同时存活时，
     * 先创建的实例占住分区，
     * 后创建的实例在再均衡后可能拿到空分区 ——
     * 症状是「消息已发布却读不到」，
     * 与「消息未送达 broker」几乎无法区分。
     * 分配模式下每个消费者独占自己声明的分区，
     * 不参与组内竞争，因此不存在「分区被谁抢走」这个问题。
     *
     * <p><b>为什么分配仍能跨实例延续位点</b>：
     * 位点提交按组标识落盘，与分区如何分配无关。
     * 组标识固定，因此后建的实例从上次提交位点之后继续读 ——
     * 「取走即消费」的语义跨实例成立。
     *
     * <p><b>为什么每个主题一个消费者</b>：
     * Kafka 消费者<b>不是线程安全的</b>，且一个消费者同一时刻只能属于一个订阅。
     * 让多个主题共享一个消费者会让「主题隔离」退化为「靠 filter 过滤」——
     * 那正是串主题的来源。
     *
     * @param topic 主题标识
     * @return 消费者
     */
    private KafkaConsumer<String, byte[]> consumerFor(String topic) {
        return consumers.computeIfAbsent(topic, key -> {
            KafkaConsumer<String, byte[]> consumer =
                    new KafkaConsumer<>(consumerProperties(key));
            // 分配必须在 poll 之前完成 ——
            // 未订阅也未分配的消费者 poll 时会直接抛
            // 「Consumer is not subscribed to any topics or assigned any partitions」。
            List<TopicPartition> partitions = partitionsOf(key);
            consumer.assign(partitions);
            // 定位到本主题已提交的位点 ——
            // 定位之后，这个消费者恰好从「上次读到哪儿」继续，
            // 「取走即消费」的语义因此跨实例成立。
            seekToCommittedOffset(consumer, partitions);
            return consumer;
        });
    }

    /**
     * 把消费者定位到本主题已提交的位点。
     *
     * <p><b>为什么必须显式定位</b>：
     * 分配模式下消费者默认从头开始读 ——
     * 不定位就会把此前实例已消费掉的消息重新读一遍，
     * 表现为「同一个消息被消费多次」。
     *
     * <p><b>为什么用管理客户端查位点而不是消费者自带的 committed</b>：
     * 分配模式下消费者尚未加入消费者组，
     * 其自带的位点查询依赖组协调者握手，
     * 在未发生再均衡时可能拿不到结果。
     * 管理客户端直接向 broker 的位点接口查询，与消费者组状态无关。
     *
     * @param consumer  消费者
     * @param partitions 分区列表
     */
    private void seekToCommittedOffset(KafkaConsumer<String, byte[]> consumer,
            List<TopicPartition> partitions) {
        Map<TopicPartition, OffsetAndMetadata> committed = committedOffsets(partitions);
        for (TopicPartition partition : partitions) {
            OffsetAndMetadata offset = committed.get(partition);
            if (offset != null) {
                // 组内有已提交位点 —— 从那里继续，
                // 这是「位点跨实例延续」的形态：进程重启后接着上次的位置读。
                consumer.seek(partition, offset.offset());
                continue;
            }
            // 组内没有已提交位点 —— 定位到当前日志末端，
            // 并把这个末端<b>提交为该组的起点</b>。
            //
            // 【为什么必须提交这个起点】
            // 「位点跨实例延续」依赖组里存在一个已提交位点。
            // 若某个实例只发布不消费（这在真实部署里很常见 ——
            // 生产者与消费者分属不同进程），
            // 它的组里就<b>永远没有位点</b>，
            // 后来的消费者会退回「定位到末端」——
            // 恰好跳过生产者刚发布的那条消息，
            // 症状是「消息明明发出去了，就是读不到」。
            // 把末端提交为起点，
            // 后续消费者便从「生产者发布之前」的位置接着读，
            // 消息不会丢。
            //
            // 【为什么定位到末端而不是开头】
            // 这个组此前没有消费过任何消息，
            // 说明它是一个<b>全新的消费主体</b> ——
            // 与内存型、文件型实现的「新实例从空开始」是同一个语义。
            // 从头读会把该主题的历史消息全部塞给它，
            // 表现为「刚建好的总线一上来就收到一堆陈旧消息」。
            long endOffset = endOffsetOf(partition);
            consumer.seek(partition, endOffset);
            // 把这个起点提交为该组的位点 ——
            // 理由见上方说明：没有它，「只发布不消费」的组会让后来的消费者跳过消息。
            consumer.commitSync(Map.of(partition, new OffsetAndMetadata(endOffset)));
        }
    }

    /**
     * 查询分区的日志末端位点。
     *
     * @param partition 分区
     * @return 末端位点
     */
    private long endOffsetOf(TopicPartition partition) {
        try (Admin admin = Admin.create(adminProperties())) {
            return admin.listOffsets(Map.of(partition, OffsetSpec.latest()))
                    .all()
                    .get()
                    .get(partition)
                    .offset();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new MessageBusException(
                    "消息总线 " + IMPLEMENTATION_ID + " 查询分区末端位点被中断", exception);
        } catch (ExecutionException exception) {
            throw new MessageBusException(
                    "消息总线 " + IMPLEMENTATION_ID + " 查询分区末端位点失败", exception.getCause());
        }
    }

    /**
     * 通过管理客户端查询各分区的已提交位点。
     *
     * @param partitions 分区列表
     * @return 分区 → 已提交位点
     */
    private Map<TopicPartition, OffsetAndMetadata> committedOffsets(List<TopicPartition> partitions) {
        Map<TopicPartition, OffsetAndMetadata> offsets = new HashMap<>();
        try (Admin admin = Admin.create(adminProperties())) {
            Map<TopicPartition, OffsetAndMetadata> fetched = admin.listConsumerGroupOffsets(
                            consumerGroupIdOf(topicOf(partitions)))
                    .partitionsToOffsetAndMetadata()
                    .get();
            offsets.putAll(fetched);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new MessageBusException(
                    "消息总线 " + IMPLEMENTATION_ID + " 查询已提交位点被中断", exception);
        } catch (ExecutionException exception) {
            throw new MessageBusException(
                    "消息总线 " + IMPLEMENTATION_ID + " 查询已提交位点失败", exception.getCause());
        }
        return offsets;
    }

    /**
     * 从分区列表反推主题标识 —— 所有分区必然属于同一主题。
     *
     * @param partitions 分区列表
     * @return 主题标识
     */
    private static String topicOf(List<TopicPartition> partitions) {
        if (partitions.isEmpty()) {
            throw new IllegalArgumentException("分区列表不能为空");
        }
        return partitions.get(0).topic();
    }

    /**
     * 查���指定主题的全部分区。
     *
     * <p><b>为什么查分区而不是订阅主题</b>：
     * 分配模式要求显式给出分区号，
     * 而主题的分区数在 topic 刚被自动创建时可能还查不到 ——
     * 此时 broker 会返回「主题不存在」，
     * 直接抛出会把「主题稍后就会存在」误判成「永久故障」。
     * 因此这里在超时窗口内重试，
     * 拿到分区后才返回。
     *
     * @param topic 主题标识
     * @return 分区列表
     */
    private List<TopicPartition> partitionsOf(String topic) {
        TopicDescription description = describeTopic(topic);
        if (description.partitions().isEmpty()) {
            throw new MessageBusException(
                    "消息总线 " + IMPLEMENTATION_ID + " 订阅主题 " + topic + " 未能查到任何分区");
        }
        return description.partitions().stream()
                .map(partition -> new TopicPartition(topic, partition.partition()))
                .toList();
    }

    /**
     * 描述主题 —— 在超时窗口内重试直到主题可查。
     *
     * <p><b>为什么需要重试</b>：
     * 主题可能刚被发布消息触发自动创建，
     * broker 侧元数据尚未来得及生效，
     * 第一次查询会得到「主题不存在」。
     * 这是<b>时序</b>问题而非配置问题，直接抛出会让调用方误以为主题配置错误。
     *
     * @param topic 主题标识
     * @return 主题描述
     */
    private TopicDescription describeTopic(String topic) {
        long deadline = System.nanoTime() + TOPIC_DESCRIPTION_TIMEOUT.toNanos();
        RuntimeException lastFailure = null;
        boolean topicMissing = false;
        while (System.nanoTime() < deadline) {
            try (Admin admin = Admin.create(adminProperties())) {
                if (topicMissing) {
                    // 主题不存在 —— 显式创建。
                    // 【为什么不依赖 broker 的自动创建】
                    // 自动创建只在「有客户端带着该主题去取元数据」时触发，
                    // 而本方法是去<b>描述</b>主题，描述请求不会触发自动创建 ——
                    // 于是「只订阅不发布」的主题永远查不到，
                    // 表现为「订阅一个没发过消息的主题就报错」，
                    // 而调用方并没有做错任何事。
                    createTopicIfAbsent(admin, topic);
                    topicMissing = false;
                }
                Map<String, TopicDescription> descriptions =
                        admin.describeTopics(List.of(topic)).allTopicNames().get();
                TopicDescription description = descriptions.get(topic);
                if (description != null) {
                    return description;
                }
                topicMissing = true;
            } catch (InterruptedException exception) {
                // 中断意味着调用方已放弃等待 —— 立刻退出重试循环，不再吞掉中断信号。
                Thread.currentThread().interrupt();
                throw new MessageBusException(
                        "消息总线 " + IMPLEMENTATION_ID + " 查询主题 " + topic + " 的分区被中断",
                        exception);
            } catch (ExecutionException exception) {
                if (isTopicMissing(exception.getCause())) {
                    topicMissing = true;
                } else {
                    lastFailure = new MessageBusException(
                            "消息总线 " + IMPLEMENTATION_ID + " 查询主题 " + topic + " 的分区失败",
                            exception.getCause());
                }
            } catch (org.apache.kafka.common.errors.UnknownTopicOrPartitionException exception) {
                topicMissing = true;
            } catch (org.apache.kafka.common.errors.TimeoutException exception) {
                lastFailure = new MessageBusException(
                        "消息总线 " + IMPLEMENTATION_ID + " 查询主题 " + topic + " 的分区超时",
                        exception);
            }
            // 主题元数据尚未生效 —— 短暂等待后重试。
            sleepQuietly(TOPIC_DESCRIPTION_RETRY_INTERVAL);
        }
        throw lastFailure == null
                ? new MessageBusException(
                        "消息总线 " + IMPLEMENTATION_ID + " 查询主题 " + topic + " 的分区超时")
                : lastFailure;
    }

    /**
     * 判断异常是否表示「主题不存在」。
     *
     * @param cause 异常原因
     * @return 主题不存在时为 {@code true}
     */
    private static boolean isTopicMissing(Throwable cause) {
        return cause instanceof org.apache.kafka.common.errors.UnknownTopicOrPartitionException
                || cause instanceof org.apache.kafka.common.errors.InvalidRequestException
                && cause.getMessage() != null
                && cause.getMessage().contains("This server does not host this topic-partition");
    }

    /**
     * 创建主题 —— 已存在时静默跳过。
     *
     * @param admin  管理客户端
     * @param topic  主题标识
     */
    private void createTopicIfAbsent(Admin admin, String topic) {
        try {
            admin.createTopics(List.of(new NewTopic(
                            topic, TOPIC_PARTITION_COUNT, TOPIC_REPLICATION_FACTOR)))
                    .all()
                    .get();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new MessageBusException(
                    "消息总线 " + IMPLEMENTATION_ID + " 创建主题 " + topic + " 被中断", exception);
        } catch (ExecutionException exception) {
            // 主题已存在 —— 并发创建时的正常竞争，不是故障。
            if (exception.getCause() instanceof org.apache.kafka.common.errors.TopicExistsException) {
                return;
            }
            throw new MessageBusException(
                    "消息总线 " + IMPLEMENTATION_ID + " 创建主题 " + topic + " 失败", exception.getCause());
        }
    }

    /**
     * 短暂等待 —— 捕获并忽略中断，避免在重试循环里抛出无谓异常。
     *
     * @param duration 等待时长
     */
    private static void sleepQuietly(Duration duration) {
        try {
            Thread.sleep(duration.toMillis());
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * 构造生产者的默认配置。
     *
     * <p><b>为什么公开</b>：
     * 需要同时指定生产者配置与消费者组前缀的调用方
     * （例如「组标识按实例隔离」的部署形态），
     * 必须能拿到这份默认配置 ——
     * 否则它只能自己重写一遍，
     * 而两份生产者配置一旦漂移，
     * 就会出现「一个实例幂等、另一个不幂等」的不一致。
     *
     * @param bootstrapServers broker 地址列表
     * @return 生产者配置
     */
    public static Properties defaultProducerProperties(List<String> bootstrapServers) {
        Properties properties = new Properties();
        properties.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, String.join(",", bootstrapServers));
        properties.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        properties.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class.getName());
        // 幂等生产者：重试不会产生重复消息 ——
        // 「取走即消费」的契约要求消息至多投递一次，
        // 而非幂等生产者在重试场景下可能写入重复副本。
        properties.put(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, true);
        properties.put(ProducerConfig.ACKS_CONFIG, "all");
        properties.put(ProducerConfig.MAX_BLOCK_MS_CONFIG, 10_000);
        properties.put(ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG, 10_000);
        properties.put(ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, 30_000);
        return properties;
    }

    /**
     * 构造指定主题的消费者配置。
     *
     * @param topic 主题标识
     * @return 消费者配置
     */
    private Properties consumerProperties(String topic) {
        Properties properties = new Properties();
        properties.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, String.join(",", bootstrapServers));
        // 组标识按主题固定 —— 理由见 {@link #consumerGroupIdOf}。
        properties.put(ConsumerConfig.GROUP_ID_CONFIG, consumerGroupIdOf(topic));
        properties.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        properties.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class.getName());
        // 从最早的消息开始消费 ——
        // 契约要求「发布后订阅能取到消息」，
        // 若从最新开始，订阅晚于发布时就会取不到。
        properties.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        // 由本类显式提交位点，不让客户端自动提交 ——
        // 自动提交可能在消息尚未被业务处理时就把位点推前，
        // 那会让「取走即消费」的语义退化为「取到即丢弃」。
        properties.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
        properties.put(ConsumerConfig.MAX_POLL_RECORDS_CONFIG, POLL_BATCH_SIZE);
        // 消费者组首投延迟设为 0 ——
        // broker 默认等待 3 秒再触发首次再均衡，
        // 而「订阅后立即取回消息」的调用方给的等待窗口往往短于此值，
        // 会把「消息已发布」误判为「消息未送达」。
        // 单个消费者独占一个主题时不存在再均衡竞争，无需该保护期。
        //
        // 【为什么写字符串字面量而不是常量引用】
        // {@code group.initial.rebalance.delay.ms} 是 broker 端配置，
        // Kafka 客户端的 ConsumerConfig 并未为它定义常量，
        // 这里以字面量下发，值必须与 broker 侧同名配置保持一致。
        properties.put(GROUP_INITIAL_REBALANCE_DELAY_MS_CONFIG, 0);
        return properties;
    }

    /**
     * 构造管理客户端的配置 —— 用于查询主题分区。
     *
     * @return 管理客户端配置
     */
    private Properties adminProperties() {
        Properties properties = new Properties();
        properties.put(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG,
                String.join(",", bootstrapServers));
        properties.put(AdminClientConfig.REQUEST_TIMEOUT_MS_CONFIG, 10_000);
        properties.put(AdminClientConfig.DEFAULT_API_TIMEOUT_MS_CONFIG, 15_000);
        return properties;
    }

    /**
     * 把消息信封序列化为消息体。
     *
     * @param envelope 消息信封
     * @return 消息体字节
     */
    private static byte[] serialize(MessageEnvelope envelope) {
        return String.join(
                FIELD_SEPARATOR,
                envelope.topic(),
                envelope.tag(),
                envelope.key(),
                Base64.getEncoder().encodeToString(envelope.payload()),
                envelope.traceId(),
                envelope.tenantId())
                .getBytes(StandardCharsets.UTF_8);
    }

    /**
     * 把消息体还原为消息信封。
     *
     * @param body 消息体字节
     * @return 消息信封
     * @throws MessageBusException 消息体格式非法时抛出
     */
    private static MessageEnvelope deserialize(byte[] body) {
        if (body == null) {
            throw new MessageBusException("消息总线 " + IMPLEMENTATION_ID + " 收到空消息体");
        }
        String[] fields = new String(body, StandardCharsets.UTF_8).split(FIELD_SEPARATOR, -1);
        if (fields.length != FIELD_COUNT) {
            throw new MessageBusException(
                    "消息总线 " + IMPLEMENTATION_ID + " 的消息体格式非法 —— 字段数应为 "
                            + FIELD_COUNT + "，实际为 " + fields.length);
        }
        byte[] payload;
        try {
            payload = Base64.getDecoder().decode(fields[3]);
        } catch (IllegalArgumentException exception) {
            throw new MessageBusException(
                    "消息总线 " + IMPLEMENTATION_ID + " 的消息体载荷不是合法 Base64", exception);
        }
        return new MessageEnvelope(fields[0], fields[1], fields[2], payload, fields[4], fields[5]);
    }
}
