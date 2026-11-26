package io.github.itaudio.agentplatform.spi.config;

import io.github.itaudio.agentplatform.spi.port.CapabilityAware;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * AI 配置来源端口 —— 第 12 层（配置中心）的可插拔边界。
 *
 * <p><b>技术栈可替换</b>：本契约的签名、返回类型与异常类型中
 * <b>禁止出现</b>任何具体配置中心的技术栈类型
 * （Nacos 客户端类型、Apollo 客户端类型、文件监听器类型）。
 * 换配置中心只换一个实现类，契约与调用方都不变。
 *
 * <p><b>「读取」与「监听」是同一端口的两件事</b>：
 * 配置中心的存在意义不只是「读到值」，
 * 更在于<b>值变了要能被感知</b> ——
 * 否则智能体会在旧配置下继续跑，且没有人知道。
 * 若两者分成两个端口，就可能出现「读得到但听不见」的组合，
 * 那是最危险的一种半可用状态。
 *
 * <p><b>变更事件必须携带变更人、前后值与来源</b>：
 * spec 要求「配置变更 SHALL 留下可追溯的审计痕迹」。
 * 少了「变更人」，无法回答「谁改的」；
 * 少了「前后值」，无法回答「改成了什么」；
 * 少了「来源」，无法回答「是哪个配置中心改的」。
 *
 * <p><b>降级必须显式可见</b>：降级实现（如文件配置）通过
 * {@link #capability()} 的 {@link #DEGRADED} 维度如实声明。
 *
 * <p><b>零技术栈</b>：本接口只用 JDK 类型。
 */
public interface AiConfigSourcePort extends CapabilityAware {

    /** 端口标识。 */
    String PORT_ID = "config.source";

    /**
     * 能力维度键名 —— 声明本实现是否为降级实现。
     *
     * <p>取值约定为字符串 {@code "true"} / {@code "false"}。
     * 与 {@code PortImplementationDescriptor.degradation()} 形成<b>双重声明</b>：
     * 前者在注册期（装配期）可见，后者在运行期经端口本身可见。
     */
    String DEGRADED = PortCapability.DEGRADED;

    /**
     * 能力维度键名 —— 声明本实现是否支持变更推送。
     *
     * <p>取值约定为字符串 {@code "true"} / {@code "false"}。
     * 轮询型实现声明 {@code "false"}，推送型实现声明 {@code "true"}。
     * 两者都满足「变更可被感知」，只是延迟不同。
     */
    String SUPPORTS_PUSH = "supportsPush";

    /**
     * 返回本实现的标识。
     *
     * <p><b>用途是部署配置与可诊断性</b>，不是能力标识 ——
     * 智能体定义中不出现本标识；实现由部署配置决定。
     *
     * @return 实现标识；不可为空白
     */
    String id();

    /**
     * 读取单个配置项。
     *
     * @param key 配置键；不可为空白
     * @return 配置值；该键不存在时返回空
     * @throws IllegalArgumentException 配置键为空白时抛出
     * @throws ConfigSourceException 读取失败时抛出（错误须可定位）
     */
    String get(String key);

    /**
     * 批量读取全部配置项。
     *
     * <p><b>为什么批量读取要作为独立方法</b>：
     * 装配期需要一次性拿到全部配置，逐项读取会把
     * N 次远程往返摊进装配流程 ——
     * 而装配期对时延敏感。
     *
     * @return 配置键值映射；无配置时返回空映射
     * @throws ConfigSourceException 读取失败时抛出（错误须可定位）
     */
    Map<String, String> getAll();

    /**
     * 监听某个配置键的变更。
     *
     * <p><b>返回的订阅句柄必须可取消</b>：
     * 监听不取消就等于永久泄漏 ——
     * 调用方在装配期反复订阅时尤其致命。
     *
     * @param key      配置键；不可为空白
     * @param listener 变更监听器；不可为 {@code null}
     * @return 订阅句柄；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     */
    ConfigSubscription watch(String key, ConfigChangeListener listener);

    /**
     * 监听全部配置键的变更。
     *
     * @param listener 变更监听器；不可为 {@code null}
     * @return 订阅句柄；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     */
    ConfigSubscription watchAll(ConfigChangeListener listener);

    /**
     * 拉取一次远端状态并派发变更事件。
     *
     * <p><b>为什么这是契约的一部分</b>：
     * 轮询型实现（如 Nacos 的长轮询封装、文件配置的轮询读取）
     * 与推送型实现（原生订阅推送）在<b>派发时机</b>上不同，
     * 但「谁负责触发一次拉取」必须有个统一的说法。
     * 把它写进契约后：
     * <ul>
     *   <li>轮询型实现由自己的后台调度调用它；</li>
     *   <li>推送型实现可实现为<b>空操作</b>（变更由远端推送直接触发）。</li>
     * </ul>
     * 它同时让<b>测试可确定性地驱动</b> ——
     * 测试直接调用一次即可断言变更被派发，不必依赖后台线程的时序。
     *
     * @throws ConfigSourceException 拉取失败时抛出（错误须可定位）
     */
    void refresh();

    /**
     * 返回本实现声明的能力维度。
     *
     * @return 能力维度；不可为 {@code null}
     */
    PortCapability capability();

    /**
     * 配置来源端口的失败异常。
     *
     * <p><b>为什么是契约的一部分</b>：
     * 调用方需要区分「该键没有配置」（业务结果，返回空即可）
     * 与「配置中心连不上」（技术故障，可降级）。
     * 若异常类型是某个技术栈的异常类型，这层判断就只能靠猜。
     *
     * <p>本异常类型只携带<b>字符串</b>信息，零技术栈类型。
     */
    class ConfigSourceException extends RuntimeException {

        /**
         * 以消息构造。
         *
         * @param message 错误消息；须可定位（指明实现标识与原因）
         */
        public ConfigSourceException(String message) {
            super(message);
        }

        /**
         * 以消息与原因构造。
         *
         * @param message 错误消息；须可定位
         * @param cause   原因
         */
        public ConfigSourceException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /**
     * 配置变更事件 —— 某个配置键的新旧取值与变更元信息。
     *
     * <p><b>为什么「变更人」是必填而不是可选</b>：
     * 配置变更是<b>会影响全局行为</b>的动作 ——
     * 没有变更人的变更事件无法追责，也就无法治理。
     * 「变更来自配置中心自身」这类情形由 {@link #changedBy()} 记为
     * 来源系统标识，而不是留空。
     *
     * @param key       配置键；不可为空白
     * @param oldValue  变更前的取值；可为 {@code null}（此前不存在该键）
     * @param newValue  变更后的取值；可为 {@code null}（该键被删除）
     * @param changedBy 变更人标识；不可为空白
     * @param source    变更来源（哪个配置中心 / 哪个实例）；不可为空白
     * @param occurredAt 变更时刻；不可为 {@code null}
     */
    record ConfigChangeEvent(
            String key,
            String oldValue,
            String newValue,
            String changedBy,
            String source,
            Instant occurredAt) {

        /**
         * 规范化构造：校验必填字段并去除首尾空白。
         *
         * @throws IllegalArgumentException 配置键、变更人或来源为空白、
         *         变更时刻为 {@code null} 时抛出
         */
        public ConfigChangeEvent {
            if (key == null || key.isBlank()) {
                throw new IllegalArgumentException("配置键不能为空");
            }
            if (changedBy == null || changedBy.isBlank()) {
                throw new IllegalArgumentException("配置变更人不能为空");
            }
            if (source == null || source.isBlank()) {
                throw new IllegalArgumentException("配置变更来源不能为空");
            }
            if (occurredAt == null) {
                throw new IllegalArgumentException("配置变更时刻不能为空");
            }
            key = key.trim();
            changedBy = changedBy.trim();
            source = source.trim();
        }

        /**
         * 判断本次变更是否为<b>删除</b>（新值为空且旧值非空）。
         *
         * @return 是删除返回 {@code true}
         */
        public boolean deletion() {
            return newValue == null && oldValue != null;
        }

        /**
         * 判断本次变更是否为<b>新增</b>（旧值为空且新值非空）。
         *
         * @return 是新增返回 {@code true}
         */
        public boolean creation() {
            return oldValue == null && newValue != null;
        }

        /**
         * 把新旧取值渲染成可读的差异说明。
         *
         * <p><b>为什么提供这个方法</b>：
         * 审计记录的「细节」字段是<b>字符串</b>，
         * 而「变更前后值」是结构化事实 ——
         * 两边靠同一个约定拼装才不至于各写各的。
         * 把约定收敛在这里，审计写入方就不必自己拼。
         *
         * @return 差异说明文本
         */
        public String diffDescription() {
            String before = oldValue == null ? "(不存在)" : oldValue;
            String after = newValue == null ? "(已删除)" : newValue;
            return "变更前=" + before + ", 变更后=" + after;
        }

        /**
         * 渲染成可直接写入审计记录「细节」字段的文本。
         *
         * <p><b>为什么把「来源」也拼进细节</b>：
         * 既有 {@code AuditEvent} 的结构是
         * 「主体 + 动作 + 目标 + 结果 + 细节」，
         * 变更人落在主体、配置键落在目标、动作落在动作类型 ——
         * 三项都有各自的落点，<b>唯独「变更来源」无处安放</b>。
         * 给既有 record 加字段会破坏所有构造调用方，
         * 而审计事件的结构是跨版本长期契约，不能为这一次需求而改动。
         * 因此把来源并入细节字段，并用<b>固定的键名格式</b>渲染，
         * 让审计记录的检索与人工核查都有稳定口径。
         *
         * @return 审计细节文本
         */
        public String auditDetail() {
            return "来源=" + source + ", " + diffDescription();
        }
    }

    /**
     * 配置变更监听器 —— 收到变更时回调。
     *
     * <p><b>为什么是契约自有的函数式接口</b>：
     * 用 {@code java.util.function.Consumer} 承载不了
     * 「监听器被拒绝时该怎么办」这个语义 ——
     * 而那恰恰是配置中心不可用时最需要表达的事。
     */
    @FunctionalInterface
    interface ConfigChangeListener {

        /**
         * 配置变更时回调。
         *
         * @param event 变更事件；不可为 {@code null}
         */
        void onChange(ConfigChangeEvent event);
    }

    /**
     * 配置订阅句柄 —— 用于取消监听。
     *
     * <p><b>实现必须幂等</b>：重复取消不得抛异常。
     */
    interface ConfigSubscription extends AutoCloseable {

        /**
         * 取消监听。
         *
         * <p>实现 SHALL 幂等 —— 重复取消不抛异常。
         */
        @Override
        void close();
    }
}
