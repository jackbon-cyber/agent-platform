package io.github.itaudio.agentplatform.adapter.contract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.spi.message.MessageBusPort;
import io.github.itaudio.agentplatform.spi.message.MessageEnvelope;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * 消息总线端口的<b>可复用契约测试套件</b> —— 与具体实现无关。
 *
 * <p><b>本类是断言的单一来源</b>：它把「一个消息总线实现必须满足什么」
 * 写成一组静态断言方法，由参数化运行器
 * （{@code MessageBusContractTest}）把各实现逐个喂进来执行。
 * 这样「同一端口的多个实现通过同一组契约测试」这条 spec 要求
 * 才是<b>结构性保证</b>而不是口头承诺 ——
 * 新增实现只需加进参数清单，就自动受全部断言约束，
 * 不需要复制粘贴任何断言。
 *
 * <p><b>为什么断言是静态方法而不是 {@code @Test} 方法</b>：
 * JUnit 5 的参数化运行器只对 {@code @ParameterizedTest} 生效，
 * 而同一组断言要对<b>每个</b>实现各跑一遍。
 * 把断言写成静态方法、由参数化运行器逐个调用，
 * 断言既只写一份，又天然按实现维度重复执行。
 *
 * <p><b>为什么断言写成静态方法</b>：断言方法必须是静态的，
 * 才能被参数化运行器逐实现调用而无需为每个实现复制一份测试类。
 *
 * <p><b>为什么传入的是工厂而不是实例</b>：
 * 每条断言都必须拿到<b>干净</b>的实现 ——
 * 「订阅超时返回空列表」这类断言只有在没有残留消息时才成立。
 * 若多条断言共用一个实例，先前发布的消息会残留到后续断言里，
 * 使契约结果依赖于断言执行顺序 —— 那不是契约，是巧合。
 * 传入工厂让每条断言各自产出一个新实例。
 *
 * <p><b>为什么断言写在测试侧而不是生产侧</b>：
 * 契约断言若写在生产代码里，它就成了「实现自己给自己打分」；
 * 放在测试侧，实现无法绕过 —— 实现只有两个选择：通过断言，或者不通过。
 *
 * <p><b>载荷比较必须用内容比较</b>：
 * {@link MessageEnvelope#payload()} 是 {@code byte[]}，
 * record 的默认 {@code equals} 对数组走<b>引用比较</b> ——
 * 两个内容相同但数组实例不同的信封不相等。
 * {@link MessageEnvelope} 因此<b>覆盖了 {@code equals} 与 {@code hashCode}</b>，
 * 改为按内容比较载荷；
 * 本套件一律用 {@link MessageEnvelope#samePayload(MessageEnvelope)}
 * 做载荷比较 —— 它是语义更明确的简写，且与覆盖后的 {@code equals} 口径一致。
 *
 * <p><b>本套件不区分「谁是谁」</b>：
 * 断言只依据实现自己声明的 {@link MessageBusPort#capability()}，
 * 不依据实现类名 —— 因此降级实现与非降级实现可以被同一套断言公平检验，
 * 而它们的差别由能力声明如实暴露。
 */
public final class MessageBusContract {

    /** 契约断言使用的等待时长 —— 短到测试不拖沓，长到足以让实现完成一次落盘。 */
    public static final Duration POLL_TIMEOUT = Duration.ofSeconds(2);

    /** 契约断言使用的标签。 */
    private static final String TAG = "contract-tag";

    /** 契约断言使用的消息键。 */
    private static final String KEY = "contract-key";

    /** 契约断言使用的追踪标识。 */
    private static final String TRACE_ID = "contract-trace";

    /** 契约断言使用的租户标识。 */
    private static final String TENANT_ID = "contract-tenant";

    /**
     * 生成一个此前未被使用过的主题标识。
     *
     * <p><b>为什么需要</b>：
     * 某些断言的前提是「该主题上没有任何消息」。
     * 用固定主题时，前一条断言发出去的消息还在队列里 ——
     * 前提不成立，断言就会读到残留数据。
     *
     * @param prefix 主题前缀，用于让主题名可读
     * @return 唯一的主题标识
     */
    private static String uniqueTopic(String prefix) {
        return "contract." + prefix + "." + UUID.randomUUID();
    }

    /**
     * 私有构造 —— 本类是断言套件，不是可实例化的组件。
     */
    private MessageBusContract() {
    }

    /**
     * 执行全部消息总线契约断言。
     *
     * <p>参数化运行器逐实现调用本方法 ——
     * 因此「同一组断言」在这里只有一份，任何实现都跑不到例外。
     *
     * @param busFactory 产出干净实现实例的工厂；不可为 {@code null}
     */
    public static void verify(Supplier<MessageBusPort> busFactory) {
        assertThat(busFactory).as("实现工厂不能为空").isNotNull();
        publishedMessageCanBePolledBack(busFactory);
        pollReturnsEmptyListOnTimeoutInsteadOfBlocking(busFactory);
        pollNeverReturnsMoreThanTheRequestedMaximum(busFactory);
        topicsAreIsolatedFromEachOther(busFactory);
        transactionalCapabilityIsDeclaredTruthfully(busFactory);
        transactionalPublishNeverThrowsEvenOnNonTransactionalImplementations(busFactory);
        transactionalPublishStillDeliversTheMessage(busFactory);
        degradationStateIsDeclared(busFactory);
        degradationAndDurabilityMustBeConsistent(busFactory);
        polledMessagesAreNotReturnedAgain(busFactory);
        publishingWithBlankTopicIsRejected(busFactory);
    }

    /**
     * 实现清单中必须同时存在降级实现与非降级实现。
     *
     * <p><b>为什么这条断言放在套件里而不是某个实现专属的测试里</b>：
     * spec 要求「每个端口 SHALL 至少提供一个降级实现」，
     * 且「降级必须显式可见」。
     * 若这条检查写死某个实现类名，
     * 后来新增的实现就不会被纳入 ——
     * 而「清单里是否真有降级实现」是<b>清单整体</b>的性质，
     * 只有同时掌握整个清单的运行器才能断言。
     *
     * <p><b>为什么不依赖类名</b>：
     * 「谁是降级实现」完全由 {@link MessageBusPort#capability()} 的
     * {@link MessageBusPort#DEGRADED} 维度回答 ——
     * 断言因此只读能力声明，新增实现无需改断言。
     *
     * @param implementations 实现清单；不可为空
     */
    public static void implementationsMustIncludeBothDegradedAndProduction(
            List<Implementation> implementations) {
        assertThat(implementations)
                .as("实现清单不能为空 —— 否则降级实现的覆盖要求无从校验")
                .isNotEmpty();
        List<Implementation> degraded = implementations.stream()
                .filter(Implementation::declaresDegradation)
                .toList();
        List<Implementation> production = implementations.stream()
                .filter(implementation -> !implementation.declaresDegradation())
                .toList();

        assertThat(degraded)
                .as("实现清单中必须至少有一个降级实现 —— "
                        + "否则依赖不可用时平台将直接失败，降级机制形同虚设")
                .isNotEmpty();
        assertThat(production)
                .as("实现清单中必须至少有一个非降级实现 —— "
                        + "否则降级与非降级无从区分，能力声明失去判别力")
                .isNotEmpty();
    }

    /**
     * 一条实现清单条目 —— 实现名称与产出干净实例的工厂。
     *
     * <p><b>为什么用工厂而非实例</b>：与本套件其余部分一致 ——
     * 每条断言都要拿到干净实例，避免断言之间互相污染。
     *
     * @param name        实现名称；用于断言失败时定位
     * @param busFactory  产出干净实现实例的工厂
     */
    public record Implementation(String name, Supplier<MessageBusPort> busFactory) {

        /**
         * 读取本实现的降级标记。
         *
         * @return 降级标记取值；未声明时返回 {@code null}
         */
        public String degradationFlag() {
            return busFactory.get().capability()
                    .attribute(MessageBusPort.DEGRADED)
                    .orElse(null);
        }

        /**
         * 判断本实现是否声明自己是降级实现。
         *
         * @return 声明为降级实现返回 {@code true}
         */
        public boolean declaresDegradation() {
            return Boolean.parseBoolean(degradationFlag());
        }
    }

    /**
     * 发布后订阅能取到消息，字段逐一相等。
     *
     * @param busFactory 实现工厂
     */
    public static void publishedMessageCanBePolledBack(Supplier<MessageBusPort> busFactory) {
        MessageBusPort bus = busFactory.get();
        // 用独立主题 —— 这条断言要求「恰好取到 1 条」，
        // 若共用主题，前一条断言的残留消息会让数量对不上。
        String topic = uniqueTopic("published");
        MessageEnvelope published = envelope(topic, "payload-content");

        bus.publish(published);

        List<MessageEnvelope> received = bus.poll(topic, 10, POLL_TIMEOUT);

        assertThat(received)
                .as("发布的消息必须能被订阅取回")
                .hasSize(1);
        MessageEnvelope actual = received.get(0);
        assertThat(actual.topic()).isEqualTo(published.topic());
        assertThat(actual.tag()).isEqualTo(published.tag());
        assertThat(actual.key()).isEqualTo(published.key());
        assertThat(actual.traceId()).isEqualTo(published.traceId());
        assertThat(actual.tenantId()).isEqualTo(published.tenantId());
        assertThat(actual.samePayload(published))
                .as("载荷必须按内容比较 —— record 的 equals 对 byte[] 走引用比较")
                .isTrue();
    }

    /**
     * 订阅超时返回空列表而非阻塞。
     *
     * <p><b>为什么每条断言都用独立主题</b>：
     * 多数断言的前提是「该主题上没有待消费消息」。
     * 若共用主题，上一条断言刚往同一主题发过消息，
     * 消息仍在队列里 —— 断言就会读到<b>残留消息</b>而非空列表，
     * 失败原因与被测行为（超时是否返回空列表）<b>毫无关系</b>。
     *
     * <p>这类失败极具迷惑性：实现是对的，断言是错的。
     * 更隐蔽的是，它只在「发布真的成功」时出现 ——
     * 若发布静默失败（消息从未入队），残留就不存在，断言反而通过。
     * 因此这里用<b>每次调用都不同</b>的主题，让「无消息」成为确定的前提。
     *
     * @param busFactory 实现工厂
     */
    public static void pollReturnsEmptyListOnTimeoutInsteadOfBlocking(
            Supplier<MessageBusPort> busFactory) {
        MessageBusPort bus = busFactory.get();

        List<MessageEnvelope> received = bus.poll(uniqueTopic("empty"), 10, Duration.ofMillis(200));

        assertThat(received)
                .as("超时必须返回空列表 —— 阻塞会让调用方线程被拖住")
                .isEmpty();
    }

    /**
     * 订阅返回条数不超过上限。
     *
     * @param busFactory 实现工厂
     */
    public static void pollNeverReturnsMoreThanTheRequestedMaximum(
            Supplier<MessageBusPort> busFactory) {
        MessageBusPort bus = busFactory.get();
        String topic = uniqueTopic("max");
        bus.publish(envelope(topic, "one"));
        bus.publish(envelope(topic, "two"));
        bus.publish(envelope(topic, "three"));

        List<MessageEnvelope> received = bus.poll(topic, 2, POLL_TIMEOUT);

        assertThat(received)
                .as("返回条数不得超过上限")
                .hasSizeLessThanOrEqualTo(2);
    }

    /**
     * 主题隔离 —— 一个主题的消息不出现在另一个主题的订阅结果里。
     *
     * @param busFactory 实现工厂
     */
    public static void topicsAreIsolatedFromEachOther(Supplier<MessageBusPort> busFactory) {
        MessageBusPort bus = busFactory.get();
        // 两个主题都用独立标识 —— 断言的前提是「另一个主题上没有任何消息」，
        // 固定主题名会让上一条断言的残留消息混进来。
        String topic = uniqueTopic("isolated");
        String otherTopic = uniqueTopic("isolated-other");
        bus.publish(envelope(topic, "only-in-first-topic"));

        List<MessageEnvelope> received = bus.poll(otherTopic, 10, POLL_TIMEOUT);

        assertThat(received)
                .as("另一个主题不得取到本主题的消息")
                .isEmpty();
    }

    /**
     * 事务性能力声明必须存在，且取值可被装配期正确判定。
     *
     * <p><b>为什么断言「存在」还不够</b>：漏声明会让装配期能力校验形同虚设；
     * 谎报（声明支持却按不支持处理，或反之）更糟 ——
     * 那会让装配期校验「通过了」却与运行期行为相反。
     * 本断言只检查<b>声明本身存在且取值合法</b>；
     * 「声明为 true 的实现必须真的提供事务语义」由实现自身的测试覆盖。
     *
     * @param busFactory 实现工厂
     */
    public static void transactionalCapabilityIsDeclaredTruthfully(
            Supplier<MessageBusPort> busFactory) {
        MessageBusPort bus = busFactory.get();
        String declared = bus.capability()
                .attribute(MessageBusPort.TRANSACTIONAL)
                .orElse(null);

        assertThat(declared)
                .as("事务性能力必须被声明 —— 漏声明会让装配期能力校验形同虚设")
                .isNotNull();
        assertThat(declared)
                .as("事务性能力的取值必须是 true 或 false —— 其他取值无法被装配期正确判定")
                .isIn("true", "false");
    }

    /**
     * 事务性发布在不支持事务的实现上不抛异常，且本地提交回调被执行。
     *
     * @param busFactory 实现工厂
     */
    public static void transactionalPublishNeverThrowsEvenOnNonTransactionalImplementations(
            Supplier<MessageBusPort> busFactory) {
        MessageBusPort bus = busFactory.get();
        List<String> commitTrail = new ArrayList<>();

        assertThatCode(() -> bus.publishTransactional(
                        envelope(uniqueTopic("transactional-payload"), "transactional-payload"),
                        () -> commitTrail.add("committed")))
                .as("不支持事务的实现不得抛异常 —— 降级路径必须让服务继续可用")
                .doesNotThrowAnyException();

        assertThat(commitTrail)
                .as("本地提交回调必须被执行 —— 降级为本地提交语义时不得跳过")
                .containsExactly("committed");
    }

    /**
     * 事务性发布后消息可被订阅取回。
     *
     * @param busFactory 实现工厂
     */
    public static void transactionalPublishStillDeliversTheMessage(
            Supplier<MessageBusPort> busFactory) {
        MessageBusPort bus = busFactory.get();
        String topic = uniqueTopic("transactional");

        bus.publishTransactional(envelope(topic, "delivered"), () -> { });

        List<MessageEnvelope> received = bus.poll(topic, 10, POLL_TIMEOUT);

        assertThat(received)
                .as("事务性发布降级后消息仍必须送达 —— 否则本地提交语义无意义")
                .hasSize(1);
    }

    /**
     * 降级标记必须被声明，使降级事实可被运行期识别。
     *
     * @param busFactory 实现工厂
     */
    public static void degradationStateIsDeclared(Supplier<MessageBusPort> busFactory) {
        MessageBusPort bus = busFactory.get();
        String degraded = bus.capability()
                .attribute(MessageBusPort.DEGRADED)
                .orElse(null);

        assertThat(degraded)
                .as("降级标记必须被声明 —— 否则降级事实无法与实现类名脱钩")
                .isNotNull();
        assertThat(degraded)
                .as("降级标记的取值必须是 true 或 false")
                .isIn("true", "false");
    }

    /**
     * 降级标记与持久化标记必须<b>互相一致</b>。
     *
     * <p><b>为什么这条断言在套件里而不在某个具体实现的测试里</b>：
     * 「降级实现谎报自己不是降级实现」是能力机制失效的典型形态 ——
     * 装配期的能力校验、快照里的降级记录、运行期的降级指标
     * 全部建立在实现<b>如实声明</b>这个前提上。
     * 若这条检查只写在某个实现的测试类里，
     * 后来新增的实现（RocketMQ、Kafka……）就不会被它约束 ——
     * 那正是本套件存在的意义：<b>与实现无关的约束，只能写在与实现无关的套件里</b>。
     *
     * <p><b>为什么是交叉校验而不是逐个断言「必须是 false」</b>：
     * 逐个断言会把套件绑死在「本套件里的实现恰好都是非降级/非持久化」这一事实上，
     * 新增一个真正的生产实现（持久化且非降级）反而会让套件失败。
     * 交叉校验只约束<b>两个维度之间不得自相矛盾</b>，
     * 任何实现都能满足，也都必须满足。
     *
     * @param busFactory 实现工厂
     */
    public static void degradationAndDurabilityMustBeConsistent(
            Supplier<MessageBusPort> busFactory) {
        MessageBusPort bus = busFactory.get();
        String degraded = bus.capability().attribute(MessageBusPort.DEGRADED).orElse(null);
        String durable = bus.capability().attribute(MessageBusPort.DURABLE).orElse(null);

        assertThat(degraded).as("降级标记必须被声明").isNotNull();
        assertThat(durable).as("持久化标记必须被声明").isNotNull();
        assertThat(Boolean.parseBoolean(degraded) && Boolean.parseBoolean(durable))
                .as("降级实现不得同时声明持久化 —— "
                        + "降级意味着能力受限，而声明持久化会让装配期误判其能力等级")
                .isFalse();
    }

    /**
     * 取走的消息不得被再次返回 —— 消费语义是「取走即消费」。
     *
     * <p><b>为什么这条断言不可省略</b>：
     * 「消费型」与「订阅型」是同一端口下两种截然不同的可观察行为。
     * 若一个实现每次都返回全部消息而另一个取走即消费，
     * 写成消费循环的调用方在后者上正常终止、在前者上<b>无限循环</b>。
     * 契约对此保持沉默时，各实现会各自选择 ——
     * 这类缺口正是「同一组契约测试」要防的。
     *
     * @param busFactory 实现工厂
     */
    public static void polledMessagesAreNotReturnedAgain(Supplier<MessageBusPort> busFactory) {
        MessageBusPort bus = busFactory.get();
        String topic = uniqueTopic("consume-once");
        bus.publish(envelope(topic, "consume-once"));

        List<MessageEnvelope> first = bus.poll(topic, 10, POLL_TIMEOUT);
        List<MessageEnvelope> second = bus.poll(topic, 10, POLL_TIMEOUT);

        assertThat(first)
                .as("首次订阅必须取到消息")
                .hasSize(1);
        assertThat(second)
                .as("已取走的消息不得被再次返回 —— 契约规定取走即消费")
                .isEmpty();
    }

    /**
     * 空主题的消息信封在<b>构造时</b>即被拒绝。
     *
     * <p><b>为什么断言的是「构造被拒」而不是「发布被拒」</b>：
     * 空主题的消息在到达总线之前就已经是无效的 ——
     * 主题是消息路由的唯一依据，空主题的消息投出去也无处可去。
     * 因此正确的失败点是<b>更早</b>的「构造信封」，
     * 而不是「调用发布」——
     * 让错误尽可能靠近病因，是本仓库一贯的取舍。
     *
     * <p>本断言同时覆盖「总线拒绝空信封」——
     * 那是被 {@code publish(null)} 这类调用触发的另一条路径。
     *
     * @param busFactory 实现工厂
     */
    public static void publishingWithBlankTopicIsRejected(Supplier<MessageBusPort> busFactory) {
        MessageBusPort bus = busFactory.get();

        assertThatThrownBy(() -> new MessageEnvelope(
                        "  ", TAG, KEY, "payload".getBytes(StandardCharsets.UTF_8),
                        TRACE_ID, TENANT_ID))
                .as("空主题信封必须在构造时被拒绝 —— 主题是消息路由的唯一依据")
                .isInstanceOf(IllegalArgumentException.class);

        assertThatThrownBy(() -> bus.publish(null))                .as("空信封必须被拒绝 —— 不得把 null 塞进消息队列")
                .isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * 构造一条契约测试用的消息信封。
     *
     * @param topic   主题标识
     * @param payload 载荷文本
     * @return 消息信封
     */
    public static MessageEnvelope envelope(String topic, String payload) {
        return new MessageEnvelope(
                topic,
                TAG,
                KEY,
                payload.getBytes(StandardCharsets.UTF_8),
                TRACE_ID,
                TENANT_ID);
    }
}
