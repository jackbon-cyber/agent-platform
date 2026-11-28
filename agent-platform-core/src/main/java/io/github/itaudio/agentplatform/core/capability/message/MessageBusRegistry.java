package io.github.itaudio.agentplatform.core.capability.message;

import io.github.itaudio.agentplatform.spi.message.MessageBusPort;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 消息总线注册表 —— 平台侧的<b>消息总线选择</b>逻辑。
 *
 * <p><b>为什么需要它</b>：
 * {@code message.bus} 端口的实现（Kafka / RocketMQ / 文件 / 内存）
 * 在端口层被解析出来，
 * 而平台内部的异步路径（编排事件、审计投递、跨组件通知）
 * 需要一个「当前部署生效的那条总线」。
 * 两者的契约一致（实现本身就是 {@link MessageBusPort}），
 * 但实例要在装配期对号入座 —— 本注册表就是那个对号入座的地方。
 *
 * <p><b>与端口注册表的分工</b>：
 * 端口注册表（{@code DefaultPortRegistry}）回答「有哪些实现<b>可选</b>」，
 * 本注册表回答「当前部署<b>选中</b>了哪一个」。
 * 前者是候选集，后者是单选结果。
 *
 * <p><b>降级必须显式可见</b>：
 * 端口解析器选中的降级实现会带着 {@code degraded = true} 记入装配快照，
 * 本注册表把<b>降级事实一并保留</b>，
 * 使「线上悄悄降级了没人知道」这条铁律在消息总线上同样成立。
 *
 * <p><b>零技术栈</b>：本类只用 JDK 类型 —— 它只认 {@link MessageBusPort} 契约，
 * 不认任何具体的消息中间件客户端类型。
 */
public final class MessageBusRegistry {

    /** 实现标识 → 总线实现。 */
    private final Map<String, MessageBusPort> buses = new LinkedHashMap<>();

    /**
     * 部署级默认总线 —— 由端口绑定阶段写入。
     *
     * <p><b>为什么需要它</b>：
     * 端口实现的标识随部署选中的实现而变
     * （如 {@code message.bus.kafka}），
     * 内部路径需要「取当前部署生效的那个」，
     * 而不是一个写死的标识。
     *
     * <p><b>为空表示未接入端口绑定</b>：
     * 此时平台内部不使用异步消息路径，既有行为完全不变。
     */
    private volatile MessageBusPort deploymentDefault;

    /** 部署级默认总线是否为降级实现。 */
    private volatile boolean deploymentDefaultDegraded;

    /** 部署级默认总线的降级原因。 */
    private volatile String deploymentDefaultDegradationReason;

    /**
     * 登记<b>部署级默认总线</b> —— 端口绑定阶段写入。
     *
     * @param bus              部署级默认总线；不可为 {@code null}
     * @param degraded         被登记的是否为降级实现
     * @param degradationReason 降级原因；未降级时可为 {@code null}
     * @return 本注册表（便于链式调用）
     * @throws IllegalArgumentException 总线为 {@code null} 时抛出
     */
    public MessageBusRegistry registerDeploymentDefault(
            MessageBusPort bus, boolean degraded, String degradationReason) {
        if (bus == null) {
            throw new IllegalArgumentException("部署级默认消息总线不能为空");
        }
        this.deploymentDefault = bus;
        this.deploymentDefaultDegraded = degraded;
        this.deploymentDefaultDegradationReason =
                degraded ? (degradationReason == null ? "降级实现" : degradationReason) : null;
        return this;
    }

    /**
     * 返回部署级默认总线。
     *
     * @return 部署级默认总线；未接入端口绑定时返回空
     */
    public Optional<MessageBusPort> deploymentDefault() {
        return Optional.ofNullable(deploymentDefault);
    }

    /**
     * 返回部署级默认总线的降级事实。
     *
     * <p><b>为什么单独提供这个出口</b>：
     * 「当前这条总线是不是降级的」必须有一个<b>明确判据</b>，
     * 而不是靠调用方去比对实现类名 ——
     * 降级实现改名、换厂商后，类名比对就失效了，
     * 而降级事实必须继续可见。
     *
     * @return 降级返回 {@code true}；未接入端口绑定时返回 {@code false}
     */
    public boolean deploymentDefaultDegraded() {
        return deploymentDefaultDegraded;
    }

    /**
     * 返回部署级默认总线的降级原因。
     *
     * @return 降级原因；未降级或未接入端口绑定时返回 {@code null}
     */
    public Optional<String> deploymentDefaultDegradationReason() {
        return Optional.ofNullable(deploymentDefaultDegradationReason);
    }

    /**
     * 注册一条消息总线。
     *
     * @param busId 总线标识；不可为空白
     * @param bus   总线实现；不可为 {@code null}
     * @return 本注册表（便于链式调用）
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public MessageBusRegistry register(String busId, MessageBusPort bus) {
        if (busId == null || busId.isBlank()) {
            throw new IllegalArgumentException("消息总线标识不能为空");
        }
        if (bus == null) {
            throw new IllegalArgumentException("消息总线实现不能为空");
        }
        buses.put(busId, bus);
        return this;
    }

    /**
     * 解析指定标识的消息总线。
     *
     * <p><b>不可用即失败，不静默回退</b>：
     * 找不到时抛异常并列出已注册的标识 ——
     * 静默回退到任意一条总线会让「配置选了 Kafka，实际发到内存」
     * 这类问题彻底无从察觉。
     *
     * @param busId 总线标识；不可为空白
     * @return 总线实现
     * @throws IllegalArgumentException 标识为空白时抛出
     * @throws IllegalStateException 总线未注册时抛出
     */
    public MessageBusPort resolve(String busId) {
        if (busId == null || busId.isBlank()) {
            throw new IllegalArgumentException("消息总线标识不能为空");
        }
        MessageBusPort bus = buses.get(busId);
        if (bus == null) {
            throw new IllegalStateException(
                    "配置的消息总线在当前环境不可用: " + busId
                            + "，已注册的可用总线: " + buses.keySet()
                            + "（装配失败，不做静默回退）");
        }
        return bus;
    }

    /**
     * 查找指定标识的消息总线，不抛异常。
     *
     * @param busId 总线标识；不可为空白
     * @return 总线实现；未注册时返回空
     */
    public Optional<MessageBusPort> find(String busId) {
        if (busId == null || busId.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(buses.get(busId));
    }

    /**
     * 返回全部已注册的总线标识。
     *
     * @return 总线标识集合
     */
    public Set<String> registeredBusIds() {
        return Set.copyOf(buses.keySet());
    }
}
