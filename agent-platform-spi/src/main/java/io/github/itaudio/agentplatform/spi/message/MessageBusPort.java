package io.github.itaudio.agentplatform.spi.message;

import io.github.itaudio.agentplatform.spi.port.CapabilityAware;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.time.Duration;
import java.util.List;

/**
 * 消息总线端口 —— 第 3 层的可插拔边界。
 *
 * <p><b>技术栈可替换</b>：本契约的签名、返回类型与异常类型中
 * <b>禁止出现</b>任何具体消息中间件客户端类型（MQ 客户端、推送 SDK）。
 * 换消息中间件只需换一个实现类，契约与调用方都不变。
 *
 * <p><b>投递语义由实现声明，而不是由契约假定</b>：
 * 「是否支持事务性投递」「是否支持过期时间」「是否支持分区键」
 * 这些维度<b>由实现通过 {@link #capability()} 如实声明</b>，
 * 并在装配期与智能体定义的要求比对 ——
 * 装配期不匹配即失败，而不是运行期才暴露。
 *
 * <p><b>事务性发布必须可降级，不得抛异常</b>：
 * {@link #publishTransactional(MessageEnvelope, Runnable)} 在不支持事务的实现上
 * <b>不得抛异常</b>，而是退化为「消息先落地 + 本地提交回调照常执行」的本地提交语义，
 * 并由 {@link #capability()} 如实声明 {@code transactional = "false"}。
 * 理由：降级实现存在的意义就是「依赖不可用时服务仍可继续」，
 * 若降级路径自己抛异常，降级就没有意义了。
 *
 * <p><b>零技术栈</b>：本接口只用 JDK 类型。
 */
public interface MessageBusPort extends CapabilityAware {

    /** 端口标识 —— 消息总线的可插拔边界标识。 */
    String PORT_ID = "message.bus";

    /**
     * 能力维度键名 —— 声明是否支持事务性投递。
     *
     * <p>取值约定为字符串 {@code "true"} / {@code "false"}，
     * 以便装配期按字符串统一比对（与 {@code PortSelection.requiredCapability()} 的口径一致）。
     */
    String TRANSACTIONAL = "transactional";

    /**
     * 能力维度键名 —— 声明是否支持消息过期时间。
     *
     * <p>取值约定为字符串 {@code "true"} / {@code "false"}。
     */
    String SUPPORTS_EXPIRATION = "supportsExpiration";

    /**
     * 能力维度键名 —— 声明是否支持分区键。
     *
     * <p>取值约定为字符串 {@code "true"} / {@code "false"}。
     */
    String SUPPORTS_PARTITION_KEY = "supportsPartitionKey";

    /**
     * 能力维度键名 —— 声明消息是否持久化（进程重启后仍可读）。
     *
     * <p><b>这是降级实现与非降级实现的可验证差异</b>：
     * 降级实现的消息随进程退出而丢失，声明 {@code "false"}；
     * 持久化实现声明 {@code "true"}。
     * 装配期据此可以判定「当前装配的是否为降级实现」，而不必依赖实现类名。
     */
    String DURABLE = "durable";

    /**
     * 能力维度键名 —— 声明本实现是否为降级实现。
     *
     * <p>取值约定为字符串 {@code "true"} / {@code "false"}。
     * 与 {@code PortImplementationDescriptor.degradation()} 形成<b>双重声明</b>：
     * 前者在注册期（装配期）可见，后者在运行期经端口本身可见。
     */
    String DEGRADED = "degraded";

    /**
     * 发布一条消息。
     *
     * <p>实现必须保证消息<b>不丢失</b>（在实现自身的能力范围内），
     * 并保证按主题隔离 —— 一个主题的消息不会出现在另一个主题的
     * {@link #poll(String, int, Duration)} 结果里。
     *
     * @param envelope 待发布的消息；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     * @throws MessageBusException 发布失败时抛出（错误须可定位）
     */
    void publish(MessageEnvelope envelope);

    /**
     * 以事务性语义发布一条消息。
     *
     * <p><b>不支持事务的实现不得抛异常</b>（见类级说明）：
     * 实现须退化为「消息落地 + {@code localCommit} 照常执行」的本地提交语义，
     * 并在 {@link #capability()} 中如实声明 {@code transactional = "false"}。
     *
     * <p><b>本地提交回调的顺序要求</b>：实现须保证
     * {@code localCommit} 被执行时消息已经落地或可落地，
     * 使「本地提交失败」与「消息已被消费」不会同时发生。
     *
     * @param envelope   待发布的消息；不可为 {@code null}
     * @param localCommit 本地提交回调；不可为 {@code null}。
     *                   在不支持事务的实现上它<b>仍会被调用</b>（本地提交语义）
     * @throws IllegalArgumentException 参数非法时抛出
     * @throws MessageBusException 发布失败时抛出（错误须可定位）
     */
    void publishTransactional(MessageEnvelope envelope, Runnable localCommit);

    /**
     * 订阅指定主题的消息。
     *
     * <p>实现必须：
     * <ul>
     *   <li>只返回属于该主题的消息（<b>主题隔离</b>）；</li>
     *   <li>返回条数<b>不超过</b> {@code max}；</li>
     *   <li>在 {@code timeout} 内没有消息时返回<b>空列表</b>，
     *       而不是无限期阻塞 —— 阻塞会让上层线程池被拖垮，
     *       且调用方无从区分「暂时没有消息」与「消息永远不会来」。</li>
     * </ul>
     *
     * <p><b>消费语义：取走即消费（consuming）</b>。
     * 本方法返回的消息<b>视为已被消费</b>，
     * 对同一主题的<b>后续</b> {@code poll} 调用<b>不得再次返回</b>。
     *
     * <p><b>为什么必须把这一点写死在契约里</b>：
     * 「消费型」与「订阅型（每次都返回全部）」是两种截然不同的投递语义 ——
     * 写成消费型后，{@code while ((m = bus.poll(topic, 10, timeout)).size() > 0)}
     * 这样的消费循环会自然终止；
     * 写成订阅型，同一段代码将<b>无限循环</b>并重复投递同一批消息。
     * 契约若对此保持沉默，各实现就会各自选择，
     * 于是同一端口出现两种可观察行为 ——
     * 这正是「可复用契约测试套件」要防的那类缺口。
     *
     * <p><b>消费失败的兜底要求</b>：
     * 实现不得在「消息已被取出但处理失败」时静默丢弃消息 ——
     * 要么消息仍可被再次取出，要么实现必须提供重投机制并如实声明。
     *
     * @param topic   主题标识；不可为空白
     * @param max     返回条数上限；必须为正整数
     * @param timeout 等待时长；不可为 {@code null}
     * @return 订阅到的消息列表，按投递顺序；无消息时返回空列表
     * @throws IllegalArgumentException 参数非法时抛出
     * @throws MessageBusException 订阅失败时抛出
     */
    List<MessageEnvelope> poll(String topic, int max, Duration timeout);

    /**
     * 返回本实现声明的能力维度。
     *
     * <p><b>必须如实声明</b>：装配期拿到的就是这份声明，
     * 若实现谎报能力（例如谎称支持事务性投递），
     * 装配期的能力校验就失去意义 —— 校验通过不等于真能事务。
     *
     * @return 能力维度；不可为 {@code null}
     */
    PortCapability capability();

    /**
     * 消息总线的失败异常。
     *
     * <p><b>为什么是契约的一部分</b>：发布失败 SHALL 返回<b>可定位</b>的错误，
     * 而「哪些错误可以降级」只能靠异常类型判断 ——
     * 若异常类型是某个中间件的客户端异常，契约里就会出现技术栈类型。
     *
     * <p>本异常类型只携带<b>字符串</b>信息，零技术栈类型。
     */
    class MessageBusException extends RuntimeException {

        /**
         * 以消息构造。
         *
         * @param message 错误消息；须可定位（指明主题、操作与原因）
         */
        public MessageBusException(String message) {
            super(message);
        }

        /**
         * 以消息与原因构造。
         *
         * @param message 错误消息；须可定位
         * @param cause   原因
         */
        public MessageBusException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
