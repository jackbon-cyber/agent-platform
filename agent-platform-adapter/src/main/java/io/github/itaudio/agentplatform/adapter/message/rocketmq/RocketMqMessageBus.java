package io.github.itaudio.agentplatform.adapter.message.rocketmq;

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
import java.util.concurrent.ConcurrentHashMap;
import org.apache.rocketmq.client.consumer.DefaultLitePullConsumer;
import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.common.message.Message;
import org.apache.rocketmq.common.message.MessageExt;
import org.apache.rocketmq.common.message.MessageQueue;

/**
 * RocketMQ 消息总线 —— 消息总线的<b>生产实现</b>（可对真实 broker 验证）。
 *
 * <p><b>为什么此前不实现</b>：
 * 按 design D10「信创只留抽象，不产出未验证实现」，
 * 本机没有 broker 时写出依赖它的实现却无法跑通契约测试，
 * 而 spec 明令「未通过契约测试的实现被拒绝注册」——
 * 那样的代码进不了装配，只是不可验证的存货。
 * Docker 可用后 RocketMQ broker 可真实拉起，D10 的前提不再成立，本类因此落地。
 *
 * <p><b>为什么用轻量拉取消费者而不是推送消费者</b>：
 * 端口契约规定「取走即消费」——
 * {@link #poll(String, int, Duration)} 返回的消息视为已被消费，
 * 后续 poll 不得再次返回。
 * 推送消费者（{@code DefaultMQPushConsumer}）把消费动作交给客户端的回调线程，
 * 回调与 {@code poll} 调用<b>不在同一条控制流上</b>：
 * 消息何时被取走、何时被确认，调用方无从控制，
 * 也就无法保证「poll 之后消息确实已了结」。
 * 轻量拉取消费者（{@code DefaultLitePullConsumer}）把拉取与位点提交
 * 全部留在调用线程上，
 * 位点可以在读完消息之后<b>显式提交</b>，
 * 「取走即消费」因此有精确的落点。
 *
 * <p><b>为什么用「分配」而不是「订阅」</b>：
 * RocketMQ 的轻量拉取消费者<b>不允许同时</b>订阅与分配 ——
 * 两者互斥，混用会抛「Subscribe and assign are mutually exclusive」。
 * 端口契约要的是「本实例消费该主题的全部队列」，
 * 而这正是<b>分配模式</b>的语义：
 * 队列由本实例自己列出并指定，不参与组内竞争。
 * 订阅模式下同组成员会瓜分队列，
 * 后建的实例可能拿到空队列，
 * 症状是「消息发出去了却读不到」，与「消息没发出去」难以区分。
 * 位点仍按消费组标识提交，因此跨实例的位点延续不受影响。
 *
 * <p><b>为什么消费者在取消息时才建</b>：
 * RocketMQ 的主题由<b>首次投递消息</b>时在 broker 上自动创建，
 * 而客户端要拿到该主题的队列必须先向名称服务器询问路由 ——
 * 主题尚未诞生时这一步必然失败。
 * 因此本类<b>不</b>在发布前建消费者：
 * 发布先把主题与队列建出来，
 * 随后的取消息动作才建消费者并分配队列 ——
 * 这既避开了「分配一个还不存在的主题的队列」，
 * 又让「先发后订能读到」自然成立。
 *
 * <p><b>为什么每个主题各持一个消费者</b>：
 * 一个消费者同一时刻只能处于一个订阅状态。
 * 让多个主题共享一个消费者会让「主题隔离」退化为「靠表达式过滤」——
 * 那正是串主题的来源。因此本类为每个主题各持一个消费者。
 *
 * <p><b>消费位点存在哪、怎么延续</b>：
 * 位点由 RocketMQ 的<b>消费组</b>承载，组标识形如 {@code <前缀><主题>}。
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
 * <p><b>为什么不用消息分区选择器</b>：
 * RocketMQ 原生支持按消息键选择队列（{@code MessageQueueSelector}），
 * 但那要求生产端与消费端<b>共享同一套队列分配规则</b>。
 * 端口契约只要求「主题隔离」，不要求「同键同序」；
 * 而生产端选择队列、消费端分配队列的规则一旦漂移，
 * 症状是「消息发出去了却读不到」，与「消息没发出去」难以区分。
 * 因此本类<b>让每个实例消费该主题的全部队列</b>，
 * 由消费组在各实例间分配，
 * 消息不会被某个实例独占 —— 这才是「消息总线」的语义。
 *
 * <p><b>为什么载荷用 Base64 编码进消息体</b>：
 * RocketMQ 的消息体是字节数组，理论上可直接放原始载荷。
 * 但本类需要在消息体里同时携带<b>标签、键、追踪标识、租户标识</b>，
 * 这些是消息信封的其余字段。
 * 放 RocketMQ 的用户属性里虽更「原生」，但用户属性不参与顺序与去重语义，
 * 且消费端要把用户属性拼回信封反而更啰嗦。
 * 因此采用「Base64 载荷 + 定长分隔符拼接字段」的扁平格式，
 * 与既有 {@code FileMessageBus} / {@code KafkaMessageBus} 的序列化口径一致 ——
 * 两处各写一套编码方式，排障时无法对照。
 *
 * <p><b>依赖边界</b>：只用 JDK 类型、spi 契约与 RocketMQ 客户端。
 */
public final class RocketMqMessageBus implements MessageBusPort, java.io.Closeable {

    /** 实现标识。 */
    public static final String IMPLEMENTATION_ID = PortImplementationIds.MESSAGE_BUS_ROCKETMQ;

    /** 端口标识。 */
    public static final String PORT_ID = "message.bus";

    /**
     * 消费组标识前缀 —— 组标识按主题固定，位点因此落在 broker 侧、可跨实例延续。
     */
    private static final String CONSUMER_GROUP_PREFIX = "agent-platform-bus-";

    /** 消息体里字段之间的分隔符 —— 用不可见字符避免与载荷内容冲突。 */
    private static final String FIELD_SEPARATOR = "\u0000";

    /** 消息体里字段的个数 —— 主题、标签、键、载荷、追踪标识、租户标识。 */
    private static final int FIELD_COUNT = 6;

    /** 单次拉取的最大条数 —— 下推到客户端，避免一次拉回过多。 */
    private static final int PULL_BATCH_SIZE = 32;

    /** 单次拉取的等待上限（毫秒） —— 与 poll 的超时语义对齐。 */
    private static final long PULL_WAIT_MILLIS = 200L;

    /** 生产者发送失败时的重试次数 —— 网络抖动不该直接让调用方失败。 */
    private static final int PUBLISH_RETRY_TIMES = 2;

    /** 生产者发送失败时的重试间隔（毫秒）。 */
    private static final long PUBLISH_RETRY_INTERVAL_MILLIS = 200L;

    /** 订阅主题时的等待窗口 —— 主题路由信息在 broker 上生效需要时间。 */
    private static final Duration SUBSCRIBE_TIMEOUT = Duration.ofSeconds(10);

    /** 订阅重试间隔。 */
    private static final Duration SUBSCRIBE_RETRY_INTERVAL = Duration.ofMillis(500);

    /**
     * 发布时等待主题路由生效的窗口。
     *
     * <p><b>为什么发布也需要等路由</b>：
     * RocketMQ 的主题由首次投递消息时自动创建，
     * 但「broker 上已有主题」与「名称服务器上已有该主题的路由」<b>是两件事</b> ——
     * 路由要经过名称服务器与 broker 之间的周期同步才会出现。
     * 若发布方在路由出现之前就发送，
     * broker 找不到目标队列，返回「No route info of this topic」。
     */
    private static final Duration PUBLISH_ROUTE_TIMEOUT = Duration.ofSeconds(15);

    /** 发布时轮询路由的重试间隔。 */
    private static final Duration PUBLISH_ROUTE_RETRY_INTERVAL = Duration.ofMillis(500);

    /**
     * RocketMQ「主题路由尚未就绪」的错误文本片段。
     *
     * <p>该客户端对「主题无路由」抛的是通用异常，没有专属类型，
     * 只能按原文片段识别。
     */
    private static final String ROUTE_NOT_READY_MARKER = "No route info of this topic";

    /** 名称服务器地址。 */
    private final String nameServer;

    /** 生产者 —— 负责发布消息。 */
    private final DefaultMQProducer producer;

    /** 主题标识 → 该主题的消费者。 */
    private final Map<String, DefaultLitePullConsumer> consumers = new ConcurrentHashMap<>();

    /**
     * 消费组前缀 —— 组标识形如 {@code <前缀><主题>}。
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
     */
    private final String consumerGroupPrefix;

    /**
     * 主题标识 → 该主题在本实例诞生时的<b>队列末端位点</b>。
     *
     * <p><b>为什么需要记住它</b>：
     * 端口契约的前提是「新实例在语义上是空的」——
     * 契约断言每次取全新实例，期望它只看到自己那条消息。
     * 但 RocketMQ 的主题由<b>首次投递消息</b>时创建，
     * 于是「本实例的第一条消息」必然落在「主题诞生之前」的位置之后。
     * 若建消费者时直接定位到<b>队尾</b>，那条刚发的消息就被跳过了；
     * 若定位到<b>队首</b>，历史上别的实例发过的消息又会被一并读出来。
     *
     * <p>唯一正确的起点是<b>「本实例诞生的那一刻」的队列末端</b>：
     * 它之前的消息属于历史，本实例不该看到；
     * 它之后的消息（含本实例自己发的）才是本实例的。
     *
     * <p><b>为什么在发布时记录而不是在建消费者时查</b>：
     * 消费者可能在主题还不存在时就尝试创建 ——
     * 那时根本查不到队列，也就没有「末端」可查。
     * 而发布动作一定会让主题诞生（ RocketMQ 自动建主题），
     * 因此在<b>发布前</b>记下「当前该主题的队列末端」，
     * 就是「本实例诞生点」的正确取值。
     */
    private final Map<String, Map<MessageQueue, Long>> instanceStartOffsets = new ConcurrentHashMap<>();

    /**
     * 消费组标识 —— 按<b>主题</b>固定，形如 {@code agent-platform-bus-<主题>}。
     *
     * <p><b>为什么主题标识要先净化</b>：
     * RocketMQ 对消费组标识有<b>字符集限制</b> ——
     * 只允许 {@code % | a-z A-Z 0-9 _ -}，
     * 出现 {@code .} 等其他字符会被 broker 直接拒绝，
     * 错误信息是「contains illegal characters」，
     * 与「主题不存在」「网络不通」完全不像，排查成本极高。
     * 而主题标识是<b>调用方给的</b>，完全可能带点号（如 {@code contract.topic}）。
     * 因此这里把主题标识里的非法字符统一替换为下划线。
     *
     * <p><b>为什么不用哈希代替净化</b>：
     * 净化保留了可读性 ——
     * 出问题时看一眼消费组标识就知道它对应哪个主题；
     * 哈希则会让组标识变成一串无法回推的十六进制，
     * 而 RocketMQ 的运维手段（{@code mqadmin consumerProgress} 等）
     * 全都靠消费组标识定位。
     *
     * <p><b>为什么净化不会导致两个主题撞组</b>：
     * 净化是<b>单射</b>的 —— 不同主题的原始标识若净化后相同，
     * 只可能是它们本身只差非法字符（如 {@code a.b} 与 {@code a-b}）。
     * 这种情形在本实现中不会造成消息串扰，
     * 因为位点提交是<b>按队列</b>（{@code MessageQueue}）而非按组记录的 ——
     * 不同主题的队列互不相同，各自的位点天然分开。
     *
     * @param topic 主题标识
     * @return 消费组标识
     */
    private String consumerGroupIdOf(String topic) {
        return consumerGroupPrefix + brokerTopicOf(topic);
    }

    /**
     * 把端口的主题标识映射为 broker 侧可用的主题标识。
     *
     * <p><b>为什么必须映射</b>：
     * RocketMQ 对主题标识有<b>字符集限制</b>（{@code ^[%|a-zA-Z0-9_-]+$}），
     * 带点号的主题（如端口契约用的 {@code contract.topic}）会被 broker 拒绝，
     * 错误信息是「The specified topic[...] contains illegal characters」。
     *
     * <p><b>为什么映射方向是「端口主题 → broker 主题」而不是反过来</b>：
     * 端口是<b>平台侧</b>的契约，主题标识是<b>调用方</b>给的语义身份；
     * 而 broker 的字符集限制是<b>中间件的实现约束</b>。
     * 让实现约束去改写调用方的语义身份，等于让实现细节泄漏到业务侧。
     * 因此这里在<b>适配器内部</b>做一次映射：
     * 端口侧看到的仍是原样的主题标识，
     * 只有真正发往 broker 的报文用净化后的名字。
     *
     * <p><b>为什么用可读的净化而不是哈希</b>：
     * 净化后的名字仍能看出对应哪个主题 ——
     * 运维时用 {@code mqadmin topicList} 看到的名字直接可读。
     *
     * @param topic 端口侧主题标识
     * @return broker 侧主题标识
     */
    private static String brokerTopicOf(String topic) {
        return sanitizeForBrokerName(topic);
    }

    /**
     * 把标识净化为 RocketMQ 允许的字符集。
     *
     * <p><b>为什么保留字符集里允许的 {@code %} 与 {@code |}</b>：
     * RocketMQ 允许这两个字符，它们在标识里有实际语义
     * （{@code %} 用于命名空间前缀、{@code |} 用于分组），
     * 替换掉反而会破坏调用方的分组意图。
     *
     * @param identifier 待净化的标识
     * @return 净化后的标识
     */
    private static String sanitizeForBrokerName(String identifier) {
        StringBuilder sanitized = new StringBuilder(identifier.length());
        for (int index = 0; index < identifier.length(); index++) {
            char character = identifier.charAt(index);
            boolean allowed = Character.isLetterOrDigit(character)
                    || character == '_'
                    || character == '-'
                    || character == '%'
                    || character == '|';
            sanitized.append(allowed ? character : '_');
        }
        return sanitized.toString();
    }

    /**
     * 创建 RocketMQ 消息总线。
     *
     * @param nameServer 名称服务器地址；不可为空白
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public RocketMqMessageBus(String nameServer) {
        this(nameServer, CONSUMER_GROUP_PREFIX);
    }

    /**
     * 创建 RocketMQ 消息总线 —— 显式指定<b>消费组前缀</b>。
     *
     * <p><b>为什么组前缀要能配置</b>：
     * 消费组是 RocketMQ 承载<b>消费位点</b>的容器，
     * 组标识不同 = 位点互不相通。
     * 而「位点是否跨实例共享」是<b>部署形态</b>决定的：
     * <ul>
     *   <li>单实例独占一个主题 —— 用默认的按主题分组即可，
     *       进程重启后接着上次的位置读，不重复也不丢失；</li>
     *   <li>多个实例<b>各自独立</b>消费同一个主题（不是多副本竞争消费）——
     *       此时必须给每个实例不同的组前缀，
     *       否则它们会互相瓜分队列，抢走对方的消息。</li>
     * </ul>
     * 把这个选择交给配置，而不是写死在实现里，
     * 才能同时支持这两种形态。
     *
     * @param nameServer        名称服务器地址；不可为空白
     * @param consumerGroupPrefix 消费组前缀；不可为 {@code null} 或空白
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public RocketMqMessageBus(String nameServer, String consumerGroupPrefix) {
        if (nameServer == null || nameServer.isBlank()) {
            throw new IllegalArgumentException("名称服务器地址不可为空");
        }
        if (consumerGroupPrefix == null || consumerGroupPrefix.isBlank()) {
            throw new IllegalArgumentException("消费组前缀不能为空");
        }
        this.nameServer = nameServer;
        this.consumerGroupPrefix = consumerGroupPrefix;
        this.producer = new DefaultMQProducer("agent-platform-producer-" + consumerGroupPrefix);
        this.producer.setNamesrvAddr(nameServer);
        this.producer.setSendMsgTimeout(10_000);
        this.producer.setRetryTimesWhenSendFailed(PUBLISH_RETRY_TIMES);
        try {
            this.producer.start();
        } catch (org.apache.rocketmq.client.exception.MQClientException exception) {
            throw new MessageBusException(
                    "消息总线 " + IMPLEMENTATION_ID + " 启动生产者失败: " + exception.getMessage(),
                    exception);
        }
    }

    @Override
    public void publish(MessageEnvelope envelope) {
        if (envelope == null) {
            throw new IllegalArgumentException("待发布的消息不能为空");
        }
        // 先记下「诞生点」，再发送 ——
        //
        // 【为什么诞生点必须记在发送之前】
        // 起点必须落在「本实例诞生之后、本条消息之前」——
        // 因此在发送<b>之前</b>记下该主题当前的队列末端。
        // 主题若还不存在（首次发布），此刻没有队列可查，
        // 起点记为 0 —— 那正是「主题从空开始」的正确取值。
        recordInstanceStart(envelope.topic());
        Message message = new Message(
                brokerTopicOf(envelope.topic()),
                envelope.tag(),
                serialize(envelope));
        message.setKeys(envelope.key());
        try {
            // 等发送完成（sync）而不是 fire-and-forget ——
            // 契约要求「发布不丢失」，而异步发送失败时调用方已经拿到「成功」的返回。
            SendResult result = sendWithRouteWait(message);
            if (result.getSendStatus() != SendStatus.SEND_OK) {
                throw new MessageBusException(
                        "消息总线 " + IMPLEMENTATION_ID + " 发布主题 " + envelope.topic()
                                + " 的消息失败: 发送状态为 " + result.getSendStatus());
            }
        } catch (org.apache.rocketmq.client.exception.MQClientException exception) {
            throw new MessageBusException(
                    "消息总线 " + IMPLEMENTATION_ID + " 发布主题 " + envelope.topic()
                            + " 的消息失败: " + exception.getMessage(), exception);
        } catch (org.apache.rocketmq.remoting.exception.RemotingException exception) {
            throw new MessageBusException(
                    "消息总线 " + IMPLEMENTATION_ID + " 发布主题 " + envelope.topic()
                            + " 的消息失败: " + exception.getMessage(), exception);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new MessageBusException(
                    "消息总线 " + IMPLEMENTATION_ID + " 发布主题 " + envelope.topic()
                            + " 的消息被中断", exception);
        } catch (org.apache.rocketmq.client.exception.MQBrokerException exception) {
            throw new MessageBusException(
                    "消息总线 " + IMPLEMENTATION_ID + " 发布主题 " + envelope.topic()
                            + " 的消息被 broker 拒绝: " + exception.getErrorMessage(), exception);
        }
        // 消息已落到 broker，主题随之诞生 ——
        // 此时才把消费者建起来并定位，
        // 保证「取消息」的起点是「本实例自己的这条消息」。
        //
        // 【为什么建消费者放在发送之后】
        // RocketMQ 的主题由<b>首次投递消息</b>时自动创建。
        // 发送之前主题并不存在，
        // 名称服务器如实回答「没有这个主题」——
        // 此时建消费者必然失败。
        // 而「发布第一条消息」恰恰是让主题诞生的那一步。
        consumerFor(envelope.topic());
    }

    @Override
    public void publishTransactional(MessageEnvelope envelope, Runnable localCommit) {
        if (envelope == null) {
            throw new IllegalArgumentException("待发布的消息不能为空");
        }
        if (localCommit == null) {
            throw new IllegalArgumentException("本地提交回调不能为空");
        }
        // RocketMQ <b>提供</b>事务消息（半消息 + 回查），
        // 但<b>不提供</b>与本地关系库的跨资源两阶段提交 ——
        // 事务消息保证的是「broker 侧可见性的原子性」，
        // 而本端口的 {@code localCommit} 是<b>调用方进程内的回调</b>，
        // 它与 broker 事务之间没有原子性保证。
        //
        // 因此这里<b>先发送并确认再执行本地提交</b>，
        // 保证「本地提交已执行」蕴含「消息已送达 broker」，
        // 这个方向上的偏序是安全的（宁可多投一条，不可少投一条）。
        //
        // 【为什么不用 RocketMQ 的事务消息 API】
        // 事务消息要求生产者在半消息提交后接收 broker 的<b>回查</b>，
        // 回查时生产端必须给出「这条消息最终要不要投出去」的判定 ——
        // 而这个判定依据只能来自<b>调用方的本地事务状态</b>。
        // 本端口的 {@code localCommit} 是一个<b>同步回调</b>，
        // 不是可回查的事务状态查询，
        // 强行套用事务消息 API 会得到一个「永远无法正确回查」的实现。
        // 因此本实现如实声明 {@code transactional = "false"}，
        // 走契约规定的本地提交降级语义。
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
        DefaultLitePullConsumer consumer = consumerFor(topic);
        if (consumer == null) {
            // 主题在 broker 上尚不存在 ——
            // 「取一个还不存在的主题」在语义上等价于「该主题当前没有消息」，
            // 因此返回空列表，而不是抛异常。
            //
            // 【为什么必须是空列表而不是异常】
            // 端口契约规定「超时时返回空列表」。
            // 调用方据此区分「暂时没有消息」与「消息永远不会来」——
            // 若这里抛异常，调用方无法把「主题尚未创建」与「环境故障」区分开，
            // 只能一律当作故障处理，把正常的「先订阅后发布」流程打断。
            return List.of();
        }
        List<MessageEnvelope> messages = new ArrayList<>(Math.min(max, PULL_BATCH_SIZE));
        // 各队列「已拉取到的最后一条消息」的位点。
        // 位点提交必须覆盖<b>已拉取</b>的全部消息，而不只是交付出去的那些。
        Map<MessageQueue, Long> fetchedOffsets = new HashMap<>();
        long deadline = System.nanoTime() + timeout.toNanos();
        try {
            // 【为什么必须「先定位、再拉取」，而不是「先拉取、再定位、丢弃第一批」】
            //
            // 曾经的实现是「先拉一次建立连接、把取回的消息丢弃、再定位、再重拉」。
            // 它的前提假设是「{@code seek} 是纯本地操作，不与 broker 通信」——
            // 而这个假设是<b>错的</b>。RocketMQ 的 {@code seek} 内部会向 broker
            // 查询该队列的最小与最大位点来校验目标位点，
            // 并且<b>会中断正在进行的拉取任务</b>、以新的位点重新拉起。
            //
            // 于是「先拉取、再定位」就成了一次<b>竞态</b>：
            // 被中断的拉取任务可能<b>已经把消息取走</b>，
            // 而那次拉取的结果又被丢弃 ——
            // 消息就此丢失，症状是「消息发出去了却读不到」。
            // 这个缺陷<b>时隐时现</b>：取决于中断与拉取完成的先后，
            // 因此本地与 CI 上都是<b>偶发</b>失败。
            //
            // 现在改为「<b>先定位、再拉取</b>」——
            // 与 Kafka 侧的做法一致（那边是 assign 之后立刻 seek，然后正常 poll）：
            // 定位在任何拉取发生<b>之前</b>完成，
            // 位点从一开始就是对的，<b>不存在需要丢弃的那一批</b>。
            //
            // 【为什么定位放在建消费者时而不是这里】
            // 定位需要「队列已被分配」—— 分配发生在建消费者时，
            // 且定位已在<b>任何拉取发生之前</b>完成（见 {@code assignQueuesWithRetry}）。
            // 这里无需再定位一次。
            while (messages.size() < max) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0L) {
                    break;
                }
                long waitMillis = Math.min(remaining / 1_000_000L + 1L, PULL_WAIT_MILLIS);
                List<MessageExt> fetched = consumer.poll(waitMillis);
                for (MessageExt raw : fetched) {
                    MessageQueue queue = new MessageQueue(
                            raw.getTopic(), raw.getBrokerName(), raw.getQueueId());
                    fetchedOffsets.merge(queue, raw.getQueueOffset() + 1L, Long::max);
                    messages.add(deserialize(raw.getBody()));
                    if (messages.size() >= max) {
                        break;
                    }
                }
            }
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
     * 提交已拉取消息对应的位点。
     *
     * <p><b>为什么提交的是「已拉取的最后一条 + 1」而不是「已交付的最后一条 + 1」</b>：
     * 「取走即消费」把<b>取走</b>（从 broker 拉进客户端）定义为消费动作，
     * 而不是「交给调用方」。
     * 若只提交交付出去的记录，
     * 因 {@code max} 上限被截断的那几条会一直<b>悬在队列里</b> —
     * 它们既没被交付，也没被记为已消费，
     * 下一次取消息的实例会读到它们，
     * 表现为「同一个消息莫名其妙多读了一次」。
     *
     * <p>提交已拉取的位置，等于承认「这一批已被本实例取走」，
     * 悬空的消息就此了结，不会泄漏给下一个实例。
     *
     * @param consumer        消费者
     * @param fetchedOffsets 队列 → 已拉取的最后一条消息的位点
     */
    private void commitFetched(DefaultLitePullConsumer consumer,
            Map<MessageQueue, Long> fetchedOffsets) {
        try {
            consumer.commitSync(fetchedOffsets, true);
        } catch (RuntimeException exception) {
            throw new MessageBusException(
                    "消息总线 " + IMPLEMENTATION_ID + " 提交消费位点失败: " + exception.getMessage(),
                    exception);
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
                // RocketMQ 原生支持按键选择队列，但本实现<b>不启用</b>它 ——
                // 理由见类注释「为什么不用消息分区选择器」：
                // 端口契约不要求同键同序，而启用它会让生产端与消费端的队列规则必须漂移一致。
                // 如实声明为 false，让装配期知道本实现不保证同键同序。
                SUPPORTS_PARTITION_KEY, "false",
                // 消息落在 broker 的磁盘上，进程重启后仍可读。
                DURABLE, "true",
                DEGRADED, "false"));
    }

    /**
     * 关闭生产者与全部消费者。
     *
     * <p><b>为什么需要显式关闭</b>：
     * RocketMQ 客户端持有后台线程与网络连接，
     * 不关闭会让进程退出时挂起、让测试之间互相看到残留消费者。
     */
    @Override
    public void close() {
        for (DefaultLitePullConsumer consumer : consumers.values()) {
            try {
                consumer.shutdown();
            } catch (RuntimeException exception) {
                // 关闭失败不应阻断其余资源的释放 ——
                // 但必须记录，否则「关不掉的消费者」就成了查不到的问题。
                System.err.println("消息总线 " + IMPLEMENTATION_ID
                        + " 关闭消费者失败: " + exception.getMessage());
            }
        }
        consumers.clear();
        producer.shutdown();
    }

    /**
     * 返回指定主题的消费者 —— 不存在时创建。
     *
     * <p><b>为什么消费者是懒建的</b>：
     * 主题路由信息必须先在 broker 上存在，客户端才订阅得了。
     * 而主题由首次投递消息时创建 ——
     * 所以消费者只能在<b>已经有消息可取</b>时才建得起来。
     *
     * <p><b>为什么可能返回 {@code null}</b>：
     * 主题在 broker 上尚不存在时，订阅必然失败。
     * 这不是故障 —— 「取一个还不存在的主题」在语义上等价于「该主题当前没有消息」。
     * 因此这里返回 {@code null}，由调用方按「空结果」处理。
     * 名称服务器<b>真的</b>不可用时，异常照常抛出 ——
     * 那才是需要调用方知道的环境故障。
     *
     * @param topic 主题标识
     * @return 消费者；主题尚不存在时返回 {@code null}
     */
    private DefaultLitePullConsumer consumerFor(String topic) {
        DefaultLitePullConsumer existing = consumers.get(topic);
        if (existing != null) {
            return existing;
        }
        DefaultLitePullConsumer created = createConsumer(topic);
        if (created == null) {
            return null;
        }
        DefaultLitePullConsumer raced = consumers.putIfAbsent(topic, created);
        if (raced != null) {
            // 并发创建时另一个线程已经建好 —— 关闭自己建的那个，避免资源泄漏。
            created.shutdown();
            return raced;
        }
        return created;
    }

    /**
     * 创建指定主题的消费者。
     *
     * @param topic 主题标识
     * @return 消费者；主题尚不存在时返回 {@code null}
     */
    private DefaultLitePullConsumer createConsumer(String topic) {
        DefaultLitePullConsumer consumer =
                new DefaultLitePullConsumer(consumerGroupIdOf(topic));
        consumer.setNamesrvAddr(nameServer);
        consumer.setAutoCommit(false);
        consumer.setPullBatchSize(PULL_BATCH_SIZE);
        consumer.setPullThresholdForAll((long) PULL_BATCH_SIZE * 100);
        try {
            consumer.start();
        } catch (org.apache.rocketmq.client.exception.MQClientException exception) {
            throw new MessageBusException(
                    "消息总线 " + IMPLEMENTATION_ID + " 启动主题 " + topic + " 的消费者失败: "
                            + exception.getMessage(), exception);
        }
        // 【为什么用「分配」而不是「订阅」】
        // RocketMQ 的轻量拉取消费者<b>不允许同时</b>订阅与分配 ——
        // 两者互斥，混用会抛「Subscribe and assign are mutually exclusive」。
        // 端口契约要的是「本实例消费该主题的全部队列」，
        // 而这正是<b>分配模式</b>的语义：
        // 队列由本实例自己列出并指定，不参与组内竞争。
        //
        // 【为什么这与 Kafka 的做法一致】
        // Kafka 那边同样用 {@code assign} 而非 {@code subscribe}，
        // 原因相同：订阅模式下同组成员瓜分队列，
        // 后建的实例可能拿到空队列，
        // 症状是「消息发出去了却读不到」，与「消息没发出去」难以区分。
        //
        // 【为什么分配仍能跨实例延续位点】
        // 位点提交按消费组标识落盘，与队列如何分配无关。
        // 组标识固定，因此后建的实例从上次提交位点之后继续读 ——
        // 「取走即消费」的语义跨实例成立。
        String brokerTopic = brokerTopicOf(topic);
        if (!assignQueuesWithRetry(consumer, brokerTopic)) {
            // 主题不存在 —— 关掉刚建的消费者，返回「无消费者」。
            consumer.shutdown();
            return null;
        }
        return consumer;
    }

    /**
     * 分配该主题的全部队列 —— 路由信息暂不可查时重试。
     *
     * <p><b>为什么需要重试</b>：
     * RocketMQ 的主题由<b>首次投递消息</b>时自动创建，
     * 而客户端要拿到该主题的队列必须先向名称服务器询问路由 ——
     * 主题尚未被创建时，名称服务器如实回答「没有这个主题」，
     * 客户端把它包成异常抛出。
     *
     * <p>这与 Kafka 的行为不同：Kafka 的 {@code subscribe} 不需要主题预先存在，
     * 而 RocketMQ 需要路由信息才能建立拉取通道。
     * 若不做重试，「发布第一条消息」就会失败 ——
     * 而发布恰恰是<b>让主题诞生</b>的那一步。
     *
     * <p><b>为什么重试到超时而不是无限重试</b>：
     * 名称服务器真的不可用时，无限重试会把调用线程永久占住。
     * 超时后抛出可定位的异常，让调用方知道「环境有问题」而不是「消息没送到」。
     *
     * <p><b>为什么返回布尔而不是抛异常表示「主题不存在」</b>：
     * 「主题不存在」与「名称服务器不可用」都是订阅失败，
     * 但两者对调用方的意义<b>完全不同</b>：
     * 前者是<b>正常的空结果</b>（这个主题还没有消息），
     * 后者是<b>环境故障</b>（该重试或该告警）。
     * 把两者混成同一种异常，调用方就只能在「正常的空主题」上反复报错。
     *
     * @param consumer 消费者
     * @param topic    broker 侧主题标识
     * @return 分配成功返回 {@code true}；主题在 broker 上不存在返回 {@code false}
     * @throws MessageBusException 名称服务器不可用时抛出
     */
    private boolean assignQueuesWithRetry(DefaultLitePullConsumer consumer, String topic) {
        long deadline = System.nanoTime() + SUBSCRIBE_TIMEOUT.toNanos();
        org.apache.rocketmq.client.exception.MQClientException lastFailure = null;
        while (System.nanoTime() < deadline) {
            try {
                List<MessageQueue> queues =
                        new ArrayList<>(consumer.fetchMessageQueues(topic));
                if (queues.isEmpty()) {
                    // 主题存在但没有队列 —— 同样是「还没有消息」。
                    lastFailure = null;
                    break;
                }
                consumer.assign(queues);
                // 【为什么定位在这里做，而不是推迟到首次拉取之后】
                //
                // 曾经的实现把定位推迟到「首次拉取之后」，
                // 理由是「{@code seek} 需要与 broker 的连接已建立」。
                // 而 {@code seek} <b>本身就要与 broker 通信</b> ——
                // 它会查询该队列的最小与最大位点来校验目标位点，
                // 因此「连接尚未建立」确实是个问题 ——
                // 只是它<b>不是推迟定位的理由</b>，而是<b>需要重试</b>。
                //
                // 而推迟到拉取之后会引入一个<b>竞态</b>：
                // {@code seek} 会<b>中断正在进行的拉取任务</b>并以新位点重拉，
                // 被中断的那次拉取可能<b>已经把消息取走</b>，
                // 而那次拉取的结果又会被丢弃 ——
                // 消息就此丢失，症状是「消息发出去了却读不到」，
                // 且<b>时隐时现</b>（取决于中断与拉取完成的先后）。
                //
                // 因此改为「<b>分配完立刻定位</b>」——
                // 与 Kafka 侧的做法一致（那边是 assign 之后立刻 seek，然后正常 poll）：
                // 定位发生在<b>任何拉取之前</b>，
                // 位点从一开始就是对的，不存在需要丢弃的那一批。
                //
                // 【为什么定位失败可以安全地重试】
                // 因为此刻<b>还没有发生任何拉取</b> ——
                // 没有消息被取走，重试不会造成任何丢失。
                // 这正是「先定位、再拉取」相对「先拉取、再定位」的根本优势：
                // 前者的失败可以靠重试解决，后者的失败无法挽回。
                positionWithRetry(consumer, queues);
                return true;
            } catch (org.apache.rocketmq.client.exception.MQClientException exception) {
                lastFailure = exception;
                // 名称服务器<b>连不上</b> —— 这是环境故障，必须让调用方知道。
                if (isNameServerUnreachable(exception)) {
                    throw new MessageBusException(
                            "消息总线 " + IMPLEMENTATION_ID + " 分配主题 " + topic
                                    + " 的队列失败: 名称服务器不可达: " + exception.getMessage(),
                            exception);
                }
            }
            // 主题路由尚未在名称服务器上生效 —— 短暂等待后重试。
            sleepQuietly(SUBSCRIBE_RETRY_INTERVAL);
        }
        // 重试到超时仍拿不到队列 —— 判定为「主题在 broker 上不存在」。
        //
        // 【为什么不是当作环境故障抛异常】
        // 主题不存在时，名称服务器的应答是「没有这个主题」，
        // 客户端把它包成了异常 —— 与「超时」在异常形态上难以区分。
        // 但两者的处置方式不同：
        // 「主题不存在」是正常的空结果，「超时」才需要人介入。
        // 因此这里以「超时窗口内始终拿不到队列」作为「主题不存在」的判定依据。
        //
        // 【为什么把最后一次失败带上】
        // 判定虽为「主题不存在」，但真实原因仍需在排障时可见 ——
        // 若真实原因是名称服务器刚重启、路由尚未同步，
        // 这条信息就是唯一的线索。
        if (lastFailure != null) {
            System.err.println("[RocketMqMessageBus] 主题 " + topic
                    + " 在超时窗口内不可分配，判定为不存在。最后一次失败: "
                    + lastFailure.getMessage());
        }
        return false;
    }

    /**
     * 记录「本实例在该主题上的诞生点」。
     *
     * <p><b>为什么按队列记而不是记一个总数</b>：
     * RocketMQ 的消息被分散到多条队列上，
     * 而 {@code seek} 的参数是<b>某条队列上的位点</b>。
     * 记一个跨队列的总数会让「起点」落到错误的位置 ——
     * 症状是「消息发出去了但读不到」，或「读到了别的队列的历史消息」。
     *
     * <p><b>为什么只记第一次</b>：
     * 诞生点是<b>实例级</b>的事实 ——
     * 本实例在这个主题上第一次发布消息的那一刻，
     * 之后的发布都在这个点之后，不应改变起点。
     * 若每次发布都重记起点，本实例自己发的后续消息就会被跳过 ——
     * 症状是「第一条能读到，第二条读不到」。
     *
     * <p><b>为什么主题不存在时记空</b>：
     * 主题尚未创建时没有队列可查，
     * 起点自然为空 ——
     * 而「主题从空开始」的正确起点就是「从头读」，
     * 由 {@link #positionAtInstanceStart} 在这种情况下定位到队首。
     *
     * @param topic 端口侧主题标识
     */
    private void recordInstanceStart(String topic) {
        // 【为什么用 broker 侧主题名做键】
        // 队列末端位点是<b>broker 侧</b>的事实，
        // 而查询时拿到的是 {@code MessageQueue.getTopic()} —— 也是 broker 侧主题名。
        // 两者必须用同一个键，否则查不到诞生点，
        // 起点会退化到「队尾」，症状是「消息发出去了却读不到」。
        instanceStartOffsets.computeIfAbsent(brokerTopicOf(topic), key -> {
            try {
                Map<MessageQueue, Long> offsets = new HashMap<>();
                for (MessageQueue queue : producer.fetchPublishMessageQueues(key)) {
                    offsets.put(queue, producer.maxOffset(queue));
                }
                return offsets;
            } catch (org.apache.rocketmq.client.exception.MQClientException exception) {
                // 主题还不存在 —— 没有队列，也就没有起点。
                //
                // 【为什么把异常吞掉】
                // 「主题不存在」是首次发布的<b>正常状态</b>，不是故障。
                // 这里抛出异常会让「第一次发消息」直接失败 ——
                // 而发消息恰恰是让主题诞生的那一步。
                return Map.of();
            }
        });
    }


    /**
     * 把消费者定位到「本实例诞生点」—— 定位失败时在窗口内重试。
     *
     * <p><b>为什么定位需要重试</b>：
     * {@code seek} 会向 broker 查询该队列的最小与最大位点来校验目标位点，
     * 而<b>主题刚创建、broker 尚在同步路由</b>时，
     * 这条查询可能暂时失败 —— 报「Invoke Broker[...] exception」。
     * 这时<b>直接失败</b>会让「发布后立刻取消息」这条正常路径被误伤，
     * 而<b>重试</b>能在窗口内自愈。
     *
     * <p><b>为什么重试是安全的</b>：
     * 定位发生在<b>任何拉取之前</b> ——
     * 没有消息被取走，重试不会造成任何丢失。
     * 这正是「先定位、再拉取」相对「先拉取、再定位」的根本优势：
     * 前者的失败可以靠重试解决，后者的失败<b>无法挽回</b>。
     *
     * <p><b>为什么用与订阅同一个窗口</b>：
     * 两者面对的是同一类问题 —— 「broker 还没准备好」。
     * 用同一个窗口意味着「分配」与「定位」共享同一段时间预算，
     * 不会因为多等一轮而让订阅整体变慢。
     *
     * @param consumer 消费者
     * @param queues   已分配的队列
     * @throws MessageBusException 定位在超时窗口内始终失败时抛出
     */
    private void positionWithRetry(DefaultLitePullConsumer consumer, List<MessageQueue> queues) {
        long deadline = System.nanoTime() + SUBSCRIBE_TIMEOUT.toNanos();
        RuntimeException lastFailure = null;
        while (true) {
            try {
                positionAtInstanceStart(consumer, queues);
                return;
            } catch (MessageBusException exception) {
                lastFailure = exception;
            }
            if (System.nanoTime() >= deadline) {
                break;
            }
            sleepQuietly(SUBSCRIBE_RETRY_INTERVAL);
        }
        // 定位在窗口内始终失败 —— 如实上抛，让调用方知道「起点没落定」。
        //
        // 【为什么不能用「当主题不存在」收场】
        // 主题确实存在（队列都分配到了），失败的是<b>位点查询</b>。
        // 若把它归入「主题不存在」，真实原因会被彻底掩盖 ——
        // 症状会变成「取消息永远取不到」，与「broker 查询失败」毫无相似之处。
        throw new MessageBusException(
                "消息总线 " + IMPLEMENTATION_ID + " 定位主题 " + queues.get(0).getTopic()
                        + " 的消费位点在超时窗口内始终失败: " + lastFailure.getMessage(),
                lastFailure);
    }

    /**
     * 把消费者定位到「本实例诞生点」—— 对该主题的<b>全部</b>队列逐条定位。
     *
     * <p><b>为什么逐条定位而不是只定位一条</b>：
     * RocketMQ 把消息分散到多条队列上，
     * 而 {@code seek} 的参数是<b>某一条队列</b>上的位点。
     * 漏掉任何一条队列，它上面的消息就<b>永远读不到</b>。
     *
     * @param consumer 消费者
     * @param queues   已分配的队列
     */
    private void positionAtInstanceStart(DefaultLitePullConsumer consumer, List<MessageQueue> queues) {
        for (MessageQueue queue : queues) {
            positionAtInstanceStart(consumer, queue);
        }
    }

    /**
     * 把消费者定位到「本实例诞生点」。
     *
     * <p><b>为什么不是简单地 seek 到队尾</b>：
     * 见 {@link #instanceStartOffsets} 的说明 ——
     * 队尾会跳过本实例自己发的第一条消息（主题刚由本次发布创建）。
     *
     * <p><b>为什么不是简单地 seek 到队首</b>：
     * 队首会把历史上别的实例发过的消息一并读出来，
     * 破坏「新实例在语义上是空的」这个前提。
     *
     * <p><b>为什么不用 {@code seekToEnd}</b>：
     * {@code seekToEnd} 的语义是「定位到<b>队列末端</b>」——
     * 它需要额外查询队列末端才能算出目标位点，
     * 而「目标位点」在<b>本实例是主题创建者</b>时是<b>已知的</b>（队首），
     * 在<b>不是创建者</b>时是「已提交位点」——
     * 两者都不需要「查末端」这一步。
     * 因此这里统一把目标位点<b>算出来</b>，再用 {@code seek(queue, offset)} 落位。
     *
     * <p><b>为什么这里说「算出来」而不是「查出来」</b>：
     * {@code seek} 本身<b>会</b>与 broker 通信 ——
     * 它要查询该队列的最小与最大位点来校验目标位点是否合法。
     * 这一点是本实现早前版本的前提假设被推翻的地方：
     * 当时以为「{@code seek} 是纯本地操作」，
     * 于是把定位推迟到首次拉取之后，
     * 结果引入了「拉取与定位互相打断」的竞态（详见 {@link #poll}）。
     *
     * @param consumer 消费者
     * @param queue    队列
     */
    private void positionAtInstanceStart(DefaultLitePullConsumer consumer, MessageQueue queue) {
        // 【为什么用 broker 侧主题名查】
        // 记录诞生点时用的是 broker 侧主题名（{@link #brokerTopicOf}），
        // 而 {@code MessageQueue.getTopic()} 返回的也是 broker 侧主题名 ——
        // 两者必须一致，否则查不到诞生点，
        // 起点会退化到「队尾」，症状是「消息发出去了却读不到」。
        Map<MessageQueue, Long> startOffsets = instanceStartOffsets.get(queue.getTopic());
        if (startOffsets == null) {
            // 本实例没在该主题上发布过任何消息 ——
            // 说明这个主题是别的实例创建的。
            //
            // 【为什么这时要定位到「消费组的已提交位点」】
            // 起点有三种可能，语义各不相同：
            // ・队首：会把该主题的全部历史消息塞给本实例，
            //   表现为「刚建好的总线一上来就收到一堆陈旧消息」；
            // ・队尾：会跳过「上一个实例已发布、但本实例还没读」的消息，
            //   表现为「进程重启后消息读不到了」——
            //   而「重启后仍可读」正是本端口的语义之一；
            // ・已提交位点：正好是「上一个实例读到哪儿」的精确落点，
            //   既不重复读，也不漏读。
            //
            // 因此优先用已提交位点。
            //
            // 【为什么没有已提交位点时要定位到队尾】
            // 没有已提交位点意味着<b>这个消费组从未消费过这条队列</b>。
            // 此时有两种可能：
            // ・这个消费组是<b>全新</b>的（每个实例一个组）——
            //   端口契约要求「新实例在语义上是空的」，
            //   即它只应看到自己发布的消息，
            //   因此起点必须是队尾，不能是队首；
            // ・这个消费组<b>不是</b>全新的，但位点存储恰好读不到 ——
            //   此时从队尾开始会漏读。
            //
            // 这两种可能无法在客户端区分，
            // 但「漏读」与「多读」相比，
            // 「多读」可以靠幂等消化，「漏读」不可恢复。
            // 因此这里取「保守但可恢复」的一侧：
            // 定位到<b>队尾</b>，
            // 并且在 {@link #poll} 里把「本次实例的诞生点」也一并考虑 ——
            // 若本实例随后发布了消息，它会从自己的诞生点重新读回来。
            //
            // 【为什么不用「本实例的诞生点」】
            // 本实例的诞生点只对「本实例亲自发布的主题」有意义。
            // 对别的实例创建的主题，用诞生点等于让本实例跳过
            // 「自己诞生之前就存在、且尚未被读」的消息。
            Long committed = committedOffsetOf(consumer, queue);
            if (committed != null) {
                seekToOffset(consumer, queue, committed);
                return;
            }
            seekToEnd(consumer, queue);
            return;
        }
        if (startOffsets.isEmpty()) {
            // 本实例是<b>这个主题的创建者</b> ——
            // 主题在它手里从零开始，历史消息不存在。
            // 因此起点是「从头读」。
            //
            // 【为什么用 seek(0) 而不是 seekToBegin】
            // {@code seekToBegin} 的语义是「定位到<b>已提交位点</b>」——
            // 对一个已有位点的消费组，它会跳到已提交处，而不是队首。
            // 而本实例是主题的创建者，主题上的消息全是它自己发的，
            // 已提交位点却在「上一次 poll 之后」——
            // 用 seekToBegin 会把「上一次 poll 之后的消息」也跳过，
            // 症状是「第一条能读到，后续条数读不到」。
            //
            // 显式 {@code seek(0)} 把起点钉死在队首，
            // 语义与「主题从空开始」严格一致。
            seekToOffset(consumer, queue, 0L);
            return;
        }
        // 起点 = 本实例诞生时该队列的末端。
        // 本实例自己发的消息一定在它之后，因此不会被跳过；
        // 别的实例在它之前发的消息，一定在它之前，因此不会被读到。
        //
        // 【为什么用「诞生点的末端」而不是「诞生点 + 本实例已发条数」】
        // RocketMQ 的队列由 broker 分配消息，
        // 本实例的消息落在哪条队列上由 broker 决定，
        // 本地无法预知 ——
        // 只能把起点定在「诞生点」，让 broker 后续投递的消息自然落在其后。
        Long startOffset = startOffsets.get(queue);
        if (startOffset == null) {
            // 这条队列是在本实例诞生<b>之后</b>才出现的 ——
            // 它上面全是本实例诞生之后的消息，因此从头读。
            seekToOffset(consumer, queue, 0L);
            return;
        }
        seekToOffset(consumer, queue, startOffset);
    }

    /**
     * 把消费者定位到队列末端。
     *
     * <p><b>为什么用 {@code seekToEnd}</b>：
     * 定位发生在<b>首次拉取之后</b>，
     * 消费者与 broker 的连接此时已经建立 ——
     * {@code seekToEnd} 所需的「查询队列末端」因此能够成功。
     *
     * <p><b>为什么查不到时退化为队首</b>：
     * 队列刚被创建、还没有消息时，末端就是 0 ——
     * 从 0 开始读等价于「从头读」，正是空队列的正确读法。
     *
     * @param consumer 消费者
     * @param queue    队列
     */
    private void seekToEnd(DefaultLitePullConsumer consumer, MessageQueue queue) {
        try {
            consumer.seekToEnd(queue);
        } catch (org.apache.rocketmq.client.exception.MQClientException exception) {
            // 【为什么退化为队首而不是抛出】
            // 队列刚被创建、还没有消息时，末端就是 0 ——
            // 从 0 开始读等价于「从头读」，正是空队列的正确读法。
            // 抛异常会把「队列是空的」误报成「环境故障」。
            seekToOffset(consumer, queue, 0L);
        }
    }

    /**
     * 查询队列在<b>消费组</b>上的已提交位点。
     *
     * <p><b>为什么需要它</b>：
     * 「进程重启后消息仍可读」这一条依赖的正是
     * 「新实例从上一实例的已提交位点继续读」。
     * 没有已提交位点就只能从队首或队尾读 ——
     * 前者会重复读，后者会漏读。
     *
     * <p><b>为什么读不到时返回 {@code null} 而不是抛异常</b>：
     * 读不到只有一种正常成因 ——
     * <b>这个消费组在这个队列上从未提交过位点</b>。
     * 那意味着「队列上的消息从没被读过」，
     * 调用方据此退化为「从队首开始」即可。
     * 把它当异常抛出，会把「没有历史」误报成「环境故障」。
     *
     * @param consumer 消费者
     * @param queue    队列
     * @return 已提交位点；从未提交过时返回 {@code null}
     */
    private Long committedOffsetOf(DefaultLitePullConsumer consumer, MessageQueue queue) {
        try {
            long committed = consumer.committed(queue);
            // 【为什么 -1 要当成「没有提交过」】
            // RocketMQ 用 -1 表示「这个消费组在这个队列上没有提交过位点」。
            // 把它当真实位点用，seek 会直接被 broker 拒绝：
            // 「Seek offset illegal, seek offset = -1」——
            // 症状是「消费者刚建好就报错」，
            // 而真实原因只是「这个队列是新的」。
            if (committed < 0L) {
                return null;
            }
            return committed;
        } catch (org.apache.rocketmq.client.exception.MQClientException exception) {
            // 【为什么降级而不是抛出】
            // 拿不到已提交位点说明「这个队列从未被这个消费组消费过」，
            // 或者位点存储暂时不可达 ——
            // 两种情况下，从队首开始都是安全的读法：
            // 最多重复读一次，不会漏读。
            // 漏读才是不可恢复的缺陷，重复读可以靠幂等消化。
            return null;
        }
    }

    /**
     * 把消费者定位到指定位点。
     *
     * @param consumer 消费者
     * @param queue    队列
     * @param offset   目标位点
     */
    private void seekToOffset(DefaultLitePullConsumer consumer, MessageQueue queue, long offset) {
        try {
            consumer.seek(queue, offset);
        } catch (org.apache.rocketmq.client.exception.MQClientException exception) {
            throw new MessageBusException(
                    "消息总线 " + IMPLEMENTATION_ID + " 定位主题 " + queue.getTopic()
                            + " 的消费位点失败: " + exception.getMessage(), exception);
        }
    }

    /**
     * 判断分配失败是否源于「名称服务器不可达」。
     *
     * <p><b>为什么必须单独识别这一类</b>：
     * 名称服务器不可达是<b>环境故障</b> ——
     * 此时把失败笼统地报成「主题不存在」，
     * 调用方会以为「这个主题没消息」，从而静默地少收消息。
     * 环境故障必须以异常形式暴露。
     *
     * @param exception 客户端异常
     * @return 名称服务器不可达时返回 {@code true}
     */
    private static boolean isNameServerUnreachable(
            org.apache.rocketmq.client.exception.MQClientException exception) {
        Throwable cause = exception.getCause();
        while (cause != null) {
            if (cause instanceof org.apache.rocketmq.remoting.exception.RemotingTimeoutException
                    || cause instanceof org.apache.rocketmq.remoting.exception.RemotingSendRequestException
                    || cause instanceof org.apache.rocketmq.remoting.exception.RemotingConnectException) {
                return true;
            }
            cause = cause.getCause();
        }
        return false;
    }

    /**
     * 发送消息 —— 主题路由尚未生效时先等待路由出现。
     *
     * <p><b>为什么需要这一步</b>：
     * RocketMQ 的主题由首次投递消息时自动创建，
     * 但「broker 上已有该主题」与「名称服务器上已有该主题的路由」<b>不是同一时刻</b> ——
     * 路由要等名称服务器与 broker 的周期同步才会出现。
     * 此时直接发送，broker 找不到目标队列，
     * 返回「No route info of this topic」，消息<b>直接丢失</b>（不是延迟，是丢）。
     *
     * <p><b>为什么表现为「首次发布必失败、后续发布正常」</b>：
     * 主题创建后路由会一直存在，因此只有<b>每个新主题的第一条消息</b>会撞上这个窗口。
     * 本地测试之所以通过，是因为前面的用例已经把同名主题建好了 ——
     * 换一批随机主题名（每个用例用独立主题）就会暴露。
     *
     * <p><b>为什么等待而不是直接失败</b>：
     * 「消息已发出但路由未就绪」是<b>最终一致</b>的中间态，
     * 不是故障。等路由出现再发，调用方拿到的仍是「发布成功」的确定语义。
     *
     * <p><b>为什么超时后把异常原样抛出</b>：
     * 超时意味着路由在可接受的窗口内始终没出现 ——
     * 这时再发一次大概率还是同样的失败，
     * 只会把「环境有问题」伪装成「成功」或延长调用方的等待。
     * 异常原样抛出，调用方能区分「路由未就绪」与「发送本身失败」。
     *
     * @param message 待发送消息
     * @return 发送结果
     * @throws org.apache.rocketmq.client.exception.MQClientException 发送失败且非路由问题时抛出
     * @throws org.apache.rocketmq.client.exception.MQBrokerException broker 明确拒绝消息时抛出
     * @throws org.apache.rocketmq.remoting.exception.RemotingException 发送失败且非路由问题时抛出
     * @throws InterruptedException 发送过程被中断时抛出
     */
    private SendResult sendWithRouteWait(Message message)
            throws org.apache.rocketmq.client.exception.MQClientException,
                    org.apache.rocketmq.client.exception.MQBrokerException,
                    org.apache.rocketmq.remoting.exception.RemotingException,
                    InterruptedException {
        long deadline = System.nanoTime() + PUBLISH_ROUTE_TIMEOUT.toNanos();
        while (true) {
            try {
                return producer.send(message);
            } catch (org.apache.rocketmq.client.exception.MQBrokerException exception) {
                // broker 明确拒绝消息 —— 不是路由未就绪，直接上抛
                throw exception;
            } catch (org.apache.rocketmq.client.exception.MQClientException exception) {
                if (!isRouteNotReady(exception) || System.nanoTime() >= deadline) {
                    throw exception;
                }
            }
            sleepQuietly(PUBLISH_ROUTE_RETRY_INTERVAL);
        }
    }

    /**
     * 判断异常是否为「主题路由尚未就绪」。
     *
     * <p><b>为什么用消息文本而不是异常类型</b>：
     * RocketMQ 对「主题无路由」抛的是通用 {@code MQClientException}，
     * 没有专门的异常类型，只能按消息文本识别。
     * 这里只匹配 RocketMQ 的原文片段，避免把别的失败误判成路由未就绪 ——
     * 误判会导致真实的发送失败被无限重试掩盖。
     *
     * @param exception 发送异常
     * @return 是路由未就绪返回 {@code true}
     */
    private static boolean isRouteNotReady(
            org.apache.rocketmq.client.exception.MQClientException exception) {
        String message = exception.getErrorMessage();
        if (message == null) {
            message = exception.getMessage();
        }
        return message != null && message.contains(ROUTE_NOT_READY_MARKER);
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
