package io.github.itaudio.agentplatform.adapter.message.rocketmq;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import io.github.itaudio.agentplatform.adapter.contract.MessageBusContract;
import io.github.itaudio.agentplatform.spi.message.MessageEnvelope;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;

/**
 * RocketMQ 消息总线的集成测试 —— 对<b>真实 broker</b> 验证。
 *
 * <p><b>为什么这个测试类存在</b>：
 * {@link MessageBusContract} 断言的是「各实现行为一致」，
 * 但它<b>不验证 RocketMQ 专属路径</b> ——
 * 名称服务器寻址、主题自动创建、队列分配、位点提交时机、
 * 轻量拉取消费者与推送消费者的行为差异。
 * 这些路径只有真实 broker 能执行，
 * 而它们恰恰是最容易出错的地方。
 *
 * <p><b>条件执行</b>：Docker 不可用或镜像拉不到时，
 * 每条测试明确标记为跳过（{@code Skipped}），
 * 在 surefire 报告里可见 —— 而不是「类根本没被发现」。
 */
class RocketMqMessageBusIntegrationTest {

    /** RocketMQ 镜像 —— 与父 pom 托管的 rocketmq-client 版本同版本。 */
    private static final DockerImageName ROCKETMQ_IMAGE =
            DockerImageName.parse("apache/rocketmq:5.3.1");

    /**
     * 名称服务器在宿主机的固定端口。
     *
     * <p><b>为什么必须是固定端口</b>：
     * RocketMQ 客户端拿到的是 broker <b>自己通告</b>的地址，
     * 客户端按通告地址回连。
     * 随机映射端口在容器启动<b>前</b>无从得知，
     * 写死 {@code localhost:9876} 时客户端会连到宿主机的 9876 而不是容器，
     * 症状是「主题不存在」或「超时」，与网络不通几乎无法区分。
     */
    private static final int NAME_SERVER_HOST_PORT = 19876;

    /**
     * 名称服务器在容器内的监听端口 —— RocketMQ 名称服务器的<b>固定默认端口</b>是 9876。
     *
     * <p><b>为什么宿主机端口与容器端口不同</b>：
     * 这里的 9876 是 RocketMQ 自己的默认端口，
     * 镜像里的 {@code mqnamesrv} 与 {@code mqbroker} 都<b>硬编码</b>了这个端口
     * （{@code NAMESRV_ADDR} 默认值即 {@code 9876}）。
     * 容器内改成别的端口就得同时改这两个脚本的参数 ——
     * 徒增变量而无收益。
     * 因此让宿主机端口（19876，避免与本机其它服务撞端口）映射到容器内 9876。
     */
    private static final int NAME_SERVER_INTERNAL_PORT = 9876;

    /** broker 在宿主机的固定端口。 */
    private static final int BROKER_HOST_PORT = 10911;

    /** broker 在容器内的监听端口 —— 与宿主机端口一致。 */
    private static final int BROKER_INTERNAL_PORT = 10911;

    /** 名称服务器容器 —— 惰性启动，启动失败则整类跳过。 */
    private static GenericContainer<?> nameServer;

    /** broker 容器 —— 惰性启动，启动失败则整类跳过。 */
    private static GenericContainer<?> broker;

    /** 容器网络 —— 名称服务器与 broker 之间的直连通道。 */
    private static Network sharedNetwork;

    /** 名称服务器的对外地址。 */
    private static String nameServerAddress;

    /**
     * 启动名称服务器与 broker。
     *
     * <p><b>为什么必须两个容器</b>：
     * RocketMQ 的架构是「名称服务器 + broker」两角色 ——
     * 名称服务器只做路由（不存消息、不参与投递），
     * broker 才真正存消息。
     * 只起 broker 不起名称服务器，broker 能启动却无法被客户端寻址。
     *
     * <p><b>为什么 broker 走容器网络别名而不是宿主机端口</b>：
     * broker 向名称服务器<b>注册自己</b>时上报的是它自己的可达地址。
     * 若让它指向宿主机映射端口，broker 内部回连时会走宿主机网络栈 ——
     * 在 Windows 宿主机 + 虚拟网卡下这条路径并不总是可靠，
     * 症状是「broker 注册超时」。
     * 走容器网络内的别名则是一条直连路径，最稳。
     */
    @BeforeAll
    static void startBroker() {
        try {
            if (!DockerClientFactory.instance().isDockerAvailable()) {
                return;
            }
            sharedNetwork = Network.newNetwork();
            nameServer = new GenericContainer<>(ROCKETMQ_IMAGE)
                    .withNetwork(sharedNetwork)
                    .withNetworkAliases("namesrv")
                    .withCreateContainerCmdModifier(cmd -> cmd.getHostConfig().withPortBindings(
                            new PortBinding(
                                    new Ports.Binding("0.0.0.0", String.valueOf(NAME_SERVER_HOST_PORT)),
                                    ExposedPort.tcp(NAME_SERVER_INTERNAL_PORT))))
                    .withEnv("JAVA_OPT_EXT", " -Xms512m -Xmx512m -Xmn256m")
                    // 用镜像的 entrypoint 角色词启动 —— 它会 exec 到正确的 bin 目录。
                    .withCommand("nameserver")
                    .waitingFor(Wait.forLogMessage(".*The Name Server boot success.*", 1)
                            .withStartupTimeout(Duration.ofMinutes(3)));
            nameServer.start();
            awaitPortReady(NAME_SERVER_HOST_PORT, Duration.ofMinutes(2));

            broker = new GenericContainer<>(ROCKETMQ_IMAGE)
                    .withNetwork(sharedNetwork)
                    .withNetworkAliases("broker")
                    .withCreateContainerCmdModifier(cmd -> cmd.getHostConfig().withPortBindings(
                            new PortBinding(
                                    new Ports.Binding("0.0.0.0", String.valueOf(BROKER_HOST_PORT)),
                                    ExposedPort.tcp(BROKER_INTERNAL_PORT))))
                    // 名称服务器地址用<b>容器网络内的别名</b>指向名称服务器容器 ——
                    // broker 在容器内寻址名称服务器，走的是容器网络，不是宿主机端口。
                    // 端口用 RocketMQ 的默认 9876 —— 镜像里的脚本按这个端口工作。
                    .withEnv("NAMESRV_ADDR", "namesrv:" + NAME_SERVER_INTERNAL_PORT)
                    .withEnv("JAVA_OPT_EXT", " -Xms512m -Xmx512m -Xmn256m")
                    // broker 会向名称服务器<b>上报自己的地址</b>，
                    // 客户端再按这个地址回连。
                    // 默认上报的是 broker 的<b>容器内网 IP</b>（如 172.x.x.x）——
                    // 宿主机上的测试进程根本路由不到那个地址，
                    // 症状是「发布时一直重试直到超时」，
                    // 与「broker 宕机」难以区分。
                    //
                    // 因此通过配置文件指定 {@code brokerIP1=localhost}，
                    // 让 broker 上报宿主机可达的地址。
                    // 端口能对上，是因为容器内 broker 监听的就是 10911，
                    // 而宿主机映射的也是 10911。
                    //
                    // 【为什么用配置文件而不是环境变量】
                    // 镜像的 entrypoint 只认 {@code nameserver}/{@code broker}/{@code controller}
                    // 三个角色词与 {@code NAMESRV_ADDR}，
                    // <b>并不处理 {@code BROKER_IP1}</b> ——
                    // 设了也不生效，症状是「环境变量明明设了，broker 仍上报容器 IP」。
                    // 而 {@code BrokerStartup} 的 {@code -c} 只接受配置文件路径，
                    // 不接受 {@code key=value} 形式的覆盖。
                    // 因此唯一可靠的通道是配置文件。
                    .withCopyToContainer(
                            MountableFile.forClasspathResource("rocketmq-broker.conf"),
                            "/home/rocketmq/rocketmq-5.3.1/conf/agent-platform-broker.conf")
                    .withCommand("broker",
                            "-c", "/home/rocketmq/rocketmq-5.3.1/conf/agent-platform-broker.conf")
                    .waitingFor(Wait.forLogMessage(".*boot success.*", 1)
                            .withStartupTimeout(Duration.ofMinutes(3)));
            broker.start();
            awaitPortReady(BROKER_HOST_PORT, Duration.ofMinutes(2));

            nameServerAddress = "localhost:" + NAME_SERVER_HOST_PORT;
        } catch (RuntimeException exception) {
            // 环境不可用 —— 不抛异常，让每条测试以 Skipped 呈现「环境限制」这个事实。
            //
            // 【为什么记录日志而不是静默吞掉】静默跳过与「环境真的不可用」
            // 在报告里长得一模一样。
            System.err.println("[RocketMqMessageBus] broker 准备失败，测试将跳过: "
                    + exception.getClass().getSimpleName() + ": " + exception.getMessage());
            nameServer = null;
            broker = null;
            nameServerAddress = null;
        }
    }

    @AfterAll
    static void stopBroker() {
        if (broker != null) {
            broker.stop();
        }
        if (nameServer != null) {
            nameServer.stop();
        }
        if (sharedNetwork != null) {
            // 网络不删会一直留在 Docker 里 ——
            // 每次跑测试都多一个「agent-platform-rocketmq」网络，排查时容易误认成残留进程。
            sharedNetwork.close();
        }
    }

    /**
     * 等待宿主机上的某个端口真正可连接。
     *
     * <p><b>为什么不能只等容器的启动日志</b>：
     * RocketMQ 的 {@code mqnamesrv} 会在<b>绑定端口之前</b>就打印
     * 「The Name Server boot success」——
     * 那条日志说的是「进程起来了」，不是「端口可用了」。
     * 在两者之间的窗口里发起连接，会得到
     * {@code RemotingSendRequestException: send request failed}，
     * 症状与「名称服务器宕机」几乎无法区分。
     *
     * <p><b>为什么必须探活而不是固定 sleep</b>：
     * 固定 sleep 在慢机器上不够、在快机器上白等；
     * 探活则「通了就走、不通就等」，且超时上限可控。
     *
     * @param port    宿主机端口
     * @param timeout 等待上限
     * @throws IllegalStateException 超时后端口仍不可连接时抛出
     */
    private static void awaitPortReady(int port, Duration timeout) {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            try (java.net.Socket socket = new java.net.Socket()) {
                socket.connect(new java.net.InetSocketAddress("127.0.0.1", port), 1000);
                return;
            } catch (java.io.IOException exception) {
                // 端口还没就绪 —— 短暂等待后重试。
                try {
                    Thread.sleep(500L);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("等待端口 " + port + " 就绪时被中断", interrupted);
                }
            }
        }
        throw new IllegalStateException("端口 " + port + " 在 " + timeout + " 内未就绪");
    }

    /**
     * 假定 RocketMQ 环境可用，否则跳过当前测试。
     */
    private static void assumeRocketMqAvailable() {
        assumeTrue(broker != null && nameServerAddress != null,
                "RocketMQ 环境不可用（Docker 不可用或 apache/rocketmq 镜像拉不到）；"
                        + "契约语义由文件型与内存型实现承载并始终执行");
    }

    @Test
    @DisplayName("3.1.2 RocketMQ 实现通过消息总线契约的全部断言")
    void rocketMqImplementationPassesTheContract() {
        assumeRocketMqAvailable();
        MessageBusContract.verify(RocketMqMessageBusIntegrationTest::newBus);
    }

    @Test
    @DisplayName("3.1.2 消息落在 broker 上 —— 换实例仍能读到")
    void messagesSurviveInstanceRestart() {
        assumeRocketMqAvailable();
        String topic = uniqueTopic("durable");
        try (RocketMqMessageBus publisher = newSharedBus()) {
            publisher.publish(new MessageEnvelope(
                    topic, "tag", "key", "载荷".getBytes(StandardCharsets.UTF_8),
                    "trace", "tenant"));
        }
        // 新实例 —— 消费组相同、位点从零开始，
        // 因此能读到先前实例发布的消息，即消息确实落在了 broker 上。
        try (RocketMqMessageBus reader = newSharedBus()) {
            List<MessageEnvelope> received = reader.poll(topic, 10, Duration.ofSeconds(20));

            assertThat(received)
                    .as("消息必须落在 broker 上 —— 换实例仍可读")
                    .hasSize(1);
            assertThat(received.get(0).samePayload(new MessageEnvelope(
                    topic, "tag", "key", "载荷".getBytes(StandardCharsets.UTF_8),
                    "trace", "tenant")))
                    .isTrue();
        }
    }

    @Test
    @DisplayName("3.1.2 主题隔离在 broker 侧生效 —— 不会串主题")
    void topicsAreIsolatedByTheBroker() {
        assumeRocketMqAvailable();
        String topic = uniqueTopic("isolated");
        String otherTopic = uniqueTopic("isolated-other");
        try (RocketMqMessageBus bus = newBus()) {
            bus.publish(new MessageEnvelope(
                    topic, "tag", "key", "载荷".getBytes(StandardCharsets.UTF_8),
                    "trace", "tenant"));

            List<MessageEnvelope> received = bus.poll(otherTopic, 10, Duration.ofSeconds(10));

            assertThat(received)
                    .as("另一个主题不得取到本主题的消息")
                    .isEmpty();
        }
    }

    /**
     * 创建一个连到测试 broker 的消息总线 —— <b>消费组按实例隔离</b>。
     *
     * <p><b>为什么组前缀每次都不同</b>：
     * 消费组是 RocketMQ 承载消费位点的容器，
     * 组标识不同 = 位点互不相通。
     * 契约断言里每一条都拿一个<b>全新的总线实例</b>，
     * 并且期望这个新实例<b>只看到自己那条消息</b> ——
     * 换句话说，契约要求「一个新实例在语义上是空的」。
     *
     * <p>这与其他实现的契约运行方式一致：
     * 文件型实现每次都换一个全新的落盘根目录，
     * 内存型实现每次都换一个全新的内存容器。
     * 若 RocketMQ 实现沿用同一个组，
     * 新实例会从共享位点继续读，
     * 把先前断言留下的消息也读出来 ——
     * 断言的不是「RocketMQ 的语义对不对」，
     * 而是「这个实例读到了不属于它的消息」。
     *
     * @return 消息总线
     */
    private static RocketMqMessageBus newBus() {
        return new RocketMqMessageBus(
                nameServerAddress,
                "agent-platform-bus-isolated-" + UUID.randomUUID() + "-");
    }

    /**
     * 创建一个连到测试 broker 的消息总线 —— <b>消费组按主题共享</b>。
     *
     * <p><b>为什么要共享组</b>：
     * 「进程重启后消息仍可读」这一条，
     * 依赖的正是「位点存在 broker 上、换实例也能接着读」——
     * 组标识一旦隔离，新实例就看不到旧实例取过什么，
     * 也就无从验证「重启后仍可读」。
     *
     * @return 消息总线
     */
    private static RocketMqMessageBus newSharedBus() {
        return new RocketMqMessageBus(nameServerAddress);
    }

    /**
     * 生成一个本次测试独有的主题标识。
     *
     * <p><b>为什么每个用例用独立主题</b>：
     * RocketMQ 的主题一旦创建就会保留，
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
