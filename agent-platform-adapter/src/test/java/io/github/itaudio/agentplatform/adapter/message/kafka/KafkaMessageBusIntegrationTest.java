package io.github.itaudio.agentplatform.adapter.message.kafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import io.github.itaudio.agentplatform.adapter.contract.MessageBusContract;
import io.github.itaudio.agentplatform.adapter.message.kafka.KafkaMessageBus;
import io.github.itaudio.agentplatform.spi.message.MessageBusPort;
import io.github.itaudio.agentplatform.spi.message.MessageEnvelope;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

/**
 * Kafka 消息总线的集成测试 —— 对<b>真实 broker</b> 验证。
 *
 * <p><b>为什么这个测试类存在</b>：
 * {@link MessageBusContract} 断言的是「各实现行为一致」，
 * 但它<b>不验证 Kafka 专属路径</b> ——
 * 生产者/消费者的序列化配置、幂等生产者、
 * {@code auto.offset.reset=earliest}、位点提交时机、
 * 主题自动创建、{@code <=>} 之外的分区语义。
 * 这些路径只有真实 broker 能执行，
 * 而它们恰恰是最容易出错的地方。
 *
 * <p><b>条件执行</b>：Docker 不可用或镜像拉不到时，
 * 每条测试明确标记为跳过（{@code Skipped}），
 * 在 surefire 报告里可见 —— 而不是「类根本没被发现」。
 */
class KafkaMessageBusIntegrationTest {

    /** Kafka 镜像 —— 与父 pom 托管的 kafka-clients 版本同代。 */
    private static final DockerImageName KAFKA_IMAGE = DockerImageName.parse("apache/kafka:3.8.1");

    /**
     * broker 在宿主机的固定端口。
     *
     * <p><b>为什么必须是固定端口而不是随机映射端口</b>：
     * Kafka 客户端拿到的元数据里带的是 broker <b>自己通告</b>的地址
     * （{@code KAFKA_ADVERTISED_LISTENERS}），客户端按通告地址回连。
     * 随机映射端口在容器启动<b>前</b>无从得知 ——
     * 写死 {@code localhost:9092} 时客户端会连到宿主机的 9092 而不是容器，
     * 症状是「主题在元数据里不存在」，与网络不通几乎无法区分。
     *
     * <p><b>为什么不用 Testcontainers 的 {@code KafkaContainer}</b>：
     * 它按 {@code confluentinc/cp-kafka} 镜像调校 ——
     * 会去写 {@code /etc/confluent/docker/ensure} 与 {@code /etc/confluent/docker/run}，
     * 而 {@code apache/kafka} 官方镜像用的是 {@code /etc/kafka/docker/run.sh}，
     * 路径完全不同，容器必然启动失败。
     * 固定端口让 {@code GenericContainer} 也能把通告地址写对。
     *
     * <p><b>为什么容器内端口与宿主机端口取同一个值</b>：
     * 通告地址 {@code localhost:<port>} 必须同时对<b>两类客户端</b>成立 ——
     * 容器外的测试进程，以及容器内的 broker 自身（协调者发现、
     * {@code __consumer_offsets} 等内部主题的读写都走这条链路）。
     * 若容器内监听 9092、宿主机映射 19092，则容器内的 broker 回连
     * {@code localhost:19092} 时无人监听，表现为
     * 「Connection to node 1 could not be established」，
     * 症状与「端口没映射」几乎无法区分。
     * 让两侧端口一致，{@code localhost:<port>} 在两处都指向同一个 broker。
     */
    private static final int BROKER_HOST_PORT = 19092;

    /** broker 在容器内的监听端口 —— 与宿主机端口一致，理由见 {@link #BROKER_HOST_PORT}。 */
    private static final int BROKER_INTERNAL_PORT = 19092;

    /** broker 在容器内的控制器端口。 */
    private static final int BROKER_CONTROLLER_INTERNAL_PORT = 9093;

    /** 容器 —— 惰性启动，启动失败则整类跳过。 */
    private static GenericContainer<?> kafka;

    /** broker 的对外地址。 */
    private static String bootstrapServers;

    @BeforeAll
    static void startBroker() {
        try {
            if (!DockerClientFactory.instance().isDockerAvailable()) {
                return;
            }
            kafka = new GenericContainer<>(KAFKA_IMAGE)
                    // 固定映射到宿主机的固定端口 —— 让通告地址在启动前即可确定。
                    .withCreateContainerCmdModifier(cmd -> cmd.getHostConfig().withPortBindings(
                            new PortBinding(
                                    new Ports.Binding("0.0.0.0", String.valueOf(BROKER_HOST_PORT)),
                                    ExposedPort.tcp(BROKER_INTERNAL_PORT))))
                    // apache/kafka 官方镜像的 KRaft 单节点模式 ——
                    // 不需要额外的 ZooKeeper 容器。
                    .withEnv("KAFKA_NODE_ID", "1")
                    .withEnv("KAFKA_PROCESS_ROLES", "broker,controller")
                    .withEnv("KAFKA_LISTENERS", "PLAINTEXT://0.0.0.0:" + BROKER_INTERNAL_PORT
                            + ",CONTROLLER://0.0.0.0:" + BROKER_CONTROLLER_INTERNAL_PORT)
                    // 通告地址必须是<b>客户端能连上的</b>地址：
                    // 客户端在容器外，因此通告宿主机的固定端口。
                    .withEnv("KAFKA_ADVERTISED_LISTENERS",
                            "PLAINTEXT://localhost:" + BROKER_HOST_PORT)
                    // 控制器法定人数里的地址是<b>broker 自己</b>用来找控制器的，
                    // 与客户端无关 —— 必须用容器内可达的地址。
                    .withEnv("KAFKA_CONTROLLER_QUORUM_VOTERS",
                            "1@localhost:" + BROKER_CONTROLLER_INTERNAL_PORT)
                    .withEnv("KAFKA_CONTROLLER_LISTENER_NAMES", "CONTROLLER")
                    .withEnv("KAFKA_LISTENER_SECURITY_PROTOCOL_MAP",
                            "CONTROLLER:PLAINTEXT,PLAINTEXT:PLAINTEXT")
                    .withEnv("KAFKA_INTER_BROKER_LISTENER_NAME", "PLAINTEXT")
                    .withEnv("KAFKA_OFFSETS_TOPIC_REPLICATION_FACTOR", "1")
                    .withEnv("KAFKA_TRANSACTION_STATE_LOG_REPLICATION_FACTOR", "1")
                    .withEnv("KAFKA_TRANSACTION_STATE_LOG_MIN_ISR", "1")
                    .withEnv("KAFKA_GROUP_INITIAL_REBALANCE_DELAY_MS", "0")
                    .withEnv("KAFKA_AUTO_CREATE_TOPICS_ENABLE", "true")
                    // 单节点 broker 上必须关闭副本相关的强制校验 ——
                    // 否则主题创建会因「副本数大于可用 broker 数」而失败。
                    .withEnv("KAFKA_OFFSETS_TOPIC_NUM_PARTITIONS", "1")
                    .withEnv("KAFKA_TRANSACTION_STATE_LOG_NUM_PARTITIONS", "1")
                    .withEnv("KAFKA_DEFAULT_REPLICATION_FACTOR", "1")
                    .withEnv("KAFKA_MIN_INSYNC_REPLICAS", "1")
                    .waitingFor(Wait.forLogMessage(".*Kafka Server started.*", 1)
                            .withStartupTimeout(Duration.ofMinutes(3)));
            kafka.start();
            bootstrapServers = "localhost:" + BROKER_HOST_PORT;
        } catch (RuntimeException exception) {
            // 环境不可用 —— 不抛异常，让每条测试以 Skipped 呈现「环境限制」这个事实。
            //
            // 【为什么记录日志而不是静默吞掉】静默跳过与「环境真的不可用」
            // 在报告里长得一模一样 —— 此前 pgvector 集成测试就因为静默吞异常，
            // 容器明明启动成功、测试却全部跳过，而报告里没有任何线索。
            System.err.println("[KafkaMessageBus] broker 准备失败，测试将跳过: "
                    + exception.getClass().getSimpleName() + ": " + exception.getMessage());
            kafka = null;
            bootstrapServers = null;
        }
    }

    @AfterAll
    static void stopBroker() {
        if (kafka != null) {
            kafka.stop();
        }
    }

    /**
     * 假定 Kafka 环境可用，否则跳过当前测试。
     */
    private static void assumeKafkaAvailable() {
        assumeTrue(kafka != null && bootstrapServers != null,
                "Kafka 环境不可用（Docker 不可用或 apache/kafka 镜像拉不到）；"
                        + "契约语义由文件型与内存型实现承载并始终执行");
    }

    @Test
    @DisplayName("3.1.2 Kafka 实现通过消息总线契约的全部断言")
    void kafkaImplementationPassesTheContract() {
        assumeKafkaAvailable();
        MessageBusContract.verify(KafkaMessageBusIntegrationTest::newBus);
    }

    @Test
    @DisplayName("3.1.2 消息落在 broker 上 —— 换实例仍能读到")
    void messagesSurviveInstanceRestart() {
        assumeKafkaAvailable();
        String topic = uniqueTopic("durable");
        try (KafkaMessageBus publisher = newSharedBus()) {
            publisher.publish(new MessageEnvelope(
                    topic, "tag", "key", "载荷".getBytes(java.nio.charset.StandardCharsets.UTF_8),
                    "trace", "tenant"));
        }
        // 新实例 —— 消费者组相同、位点从零开始，
        // 因此能读到先前实例发布的消息，即消息确实落在了 broker 上。
        try (KafkaMessageBus reader = newSharedBus()) {
            List<MessageEnvelope> received = reader.poll(topic, 10, Duration.ofSeconds(20));

            assertThat(received)
                    .as("消息必须落在 broker 上 —— 换实例仍可读")
                    .hasSize(1);
            assertThat(received.get(0).samePayload(new MessageEnvelope(
                    topic, "tag", "key", "载荷".getBytes(java.nio.charset.StandardCharsets.UTF_8),
                    "trace", "tenant")))
                    .isTrue();
        }
    }

    @Test
    @DisplayName("3.1.2 主题隔离在 broker 侧生效 —— 不会串主题")
    void topicsAreIsolatedByTheBroker() {
        assumeKafkaAvailable();
        String topic = uniqueTopic("isolated");
        String otherTopic = uniqueTopic("isolated-other");
        try (KafkaMessageBus bus = newBus()) {
            bus.publish(new MessageEnvelope(
                    topic, "tag", "key", "载荷".getBytes(java.nio.charset.StandardCharsets.UTF_8),
                    "trace", "tenant"));

            List<MessageEnvelope> received = bus.poll(otherTopic, 10, Duration.ofSeconds(10));

            assertThat(received)
                    .as("另一个主题不得取到本主题的消息")
                    .isEmpty();
        }
    }

    /**
     * 创建一个连到测试 broker 的消息总线 —— <b>组标识按实例隔离</b>。
     *
     * <p><b>为什么组前缀每次都不同</b>：
     * 消费者组是 Kafka 承载消费位点的容器，
     * 组标识不同 = 位点互不相通。
     * 契约断言里每一条都拿一个<b>全新的总线实例</b>，
     * 并且期望这个新实例<b>只看到自己那条消息</b> ——
     * 换句话说，契约要求「一个新实例在语义上是空的」。
     *
     * <p>这与其他实现的契约运行方式一致：
     * 文件型实现每次都换一个全新的落盘根目录，
     * 内存型实现每次都换一个全新的内存容器。
     * 若 Kafka 实现沿用同一个组，
     * 新实例会从共享位点继续读，
     * 把先前断言留下的消息也读出来 ——
     * 断言的不是「Kafka 的语义对不对」，
     * 而是「这个实例读到了不属于它的消息」。
     *
     * @return 消息总线
     */
    private static KafkaMessageBus newBus() {
        return new KafkaMessageBus(
                List.of(bootstrapServers),
                KafkaMessageBus.defaultProducerProperties(List.of(bootstrapServers)),
                "agent-platform-bus-isolated-" + UUID.randomUUID() + "-");
    }

    /**
     * 创建一个连到测试 broker 的消息总线 —— <b>组标识按主题共享</b>。
     *
     * <p><b>为什么要共享组</b>：
     * 「进程重启后消息仍可读」这一条，
     * 依赖的正是「位点存在 broker 上、换实例也能接着读」——
     * 组标识一旦隔离，新实例就看不到旧实例取过什么，
     * 也就无从验证「重启后仍可读」。
     *
     * @return 消息总线
     */
    private static KafkaMessageBus newSharedBus() {
        return new KafkaMessageBus(List.of(bootstrapServers));
    }

    /**
     * 生成一个本次测试独有的主题标识。
     *
     * <p><b>为什么每个用例用独立主题</b>：
     * Kafka 的主题一旦创建就会保留，
     * 多条用例共用一个主题时，先前用例的残留消息会污染后一条 ——
     * 那不是缺陷，是环境残留。
     *
     * @param prefix 主题前缀
     * @return 主题标识
     */
    private static String uniqueTopic(String prefix) {
        return "contract-" + prefix + "-" + UUID.randomUUID();
    }
}
