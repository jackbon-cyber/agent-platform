package io.github.itaudio.agentplatform.spi.config;

import io.github.itaudio.agentplatform.spi.port.CapabilityAware;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * AI 注册中心端口 —— 第 13 层（注册中心）的可插拔边界。
 *
 * <p><b>技术栈可替换</b>：本契约的签名、返回类型与异常类型中
 * <b>禁止出现</b>任何具体注册中心的技术栈类型
 * （Nacos 客户端类型、Eureka 客户端类型）。换注册中心只换一个实现类。
 *
 * <p><b>它与既有 {@code spi.governance.AgentRegistryClient} 的分工</b>：
 * <ul>
 *   <li>{@code AgentRegistryClient} 管理的是<b>智能体定义的版本</b>
 *       —— 发布、回滚、归档、共享，属于「智能体治理」；</li>
 *   <li>本端口管理的是<b>服务实例</b> —— 注册、发现、心跳、注销，
 *       属于「运行时寻址」。</li>
 * </ul>
 * <b>键语义不同，因此不继承、不复用</b>：
 * 注册中心里的一次注册，键是「服务名 + 实例地址」；
 * 而版本指针的键是「智能体名 + 版本号」。
 * 把两者塞进同一个接口会让「注销一个实例」与「归档一个版本」混为一谈。
 *
 * <p><b>「注销」与「心跳」必须成对存在</b>：
 * 只有注册没有注销，注册表会无限增长；
 * 只有心跳没有注销，实例崩溃后要被等一个心跳超时才能被发现 ——
 * 而那段时间里调用方会拿到一个已死的地址。
 * 两者共同提供「临时实例」的最终清理路径。
 *
 * <p><b>降级必须显式可见</b>：降级实现（如本地注册表）通过
 * {@link #capability()} 的 {@link #DEGRADED} 维度如实声明。
 *
 * <p><b>零技术栈</b>：本接口只用 JDK 类型。
 */
public interface AiRegistryPort extends CapabilityAware {

    /** 端口标识。 */
    String PORT_ID = "config.registry";

    /**
     * 能力维度键名 —— 声明本实现是否为降级实现。
     *
     * <p>取值约定为字符串 {@code "true"} / {@code "false"}。
     */
    String DEGRADED = PortCapability.DEGRADED;

    /**
     * 能力维度键名 —— 声明本实现是否支持版本指针。
     *
     * <p>取值约定为字符串 {@code "true"} / {@code "false"}。
     * 支持时 {@link #currentVersion(String)} 与
     * {@link #publishVersion(String, String)} 可用。
     */
    String SUPPORTS_VERSION_POINTER = "supportsVersionPointer";

    /**
     * 返回本实现的标识。
     *
     * @return 实现标识；不可为空白
     */
    String id();

    /**
     * 注册一个服务实例。
     *
     * <p><b>幂等</b>：同一 {@code (serviceName, instanceId)} 重复注册
     * SHALL 更新既有注册项而非报错 ——
     * 实例重启后以相同实例标识重新注册是常态，不是异常。
     *
     * @param registration 注册请求；不可为 {@code null}
     * @return 注册后的实例描述；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     * @throws RegistryException 注册失败时抛出（错误须可定位）
     */
    RegisteredInstance register(InstanceRegistration registration);

    /**
     * 注销一个服务实例。
     *
     * <p><b>幂等</b>：注销一个不存在的实例 SHALL 不抛异常 ——
     * 「注销」常出现在实例已经消失的清理路径上，
     * 那时它必须仍然成功返回。
     *
     * @param serviceName 服务名；不可为空白
     * @param instanceId  实例标识；不可为空白
     * @throws IllegalArgumentException 参数非法时抛出
     * @throws RegistryException 注销失败时抛出（错误须可定位）
     */
    void deregister(String serviceName, String instanceId);

    /**
     * 续期心跳。
     *
     * <p><b>心跳只续期，不注册</b>：心跳是给<b>已注册</b>实例续命的，
     * 对未注册实例的心跳 SHALL 被拒绝 ——
     * 否则一个忘记注册就持续发心跳的实例会「活着」却无法被发现。
     *
     * @param serviceName 服务名；不可为空白
     * @param instanceId  实例标识；不可为空白
     * @throws IllegalArgumentException 参数非法时抛出
     * @throws RegistryException 心跳失败，或实例未注册时抛出（错误须可定位）
     */
    void heartbeat(String serviceName, String instanceId);

    /**
     * 发现某服务名下的健康实例。
     *
     * <p><b>只返回健康实例</b>：心跳已超期的实例不算健康 ——
     * 把已死实例交给调用方，调用方只能在真正发起调用时才失败，
     * 而那时错误信息已经丢失了「根因是实例失联」这条线索。
     *
     * @param serviceName 服务名；不可为空白
     * @return 健康实例列表；无健康实例时返回空列表
     * @throws IllegalArgumentException 服务名为空白时抛出
     * @throws RegistryException 发现失败时抛出（错误须可定位）
     */
    List<RegisteredInstance> discover(String serviceName);

    /**
     * 列出某服务名下的全部实例（含不健康的），按注册时间升序。
     *
     * <p><b>与 {@link #discover(String)} 的分工</b>：
     * 前者回答「现在能用谁」（运维与治理视角），
     * 后者回答「注册了什么」（排障与对账视角）。
     *
     * @param serviceName 服务名；不可为空白
     * @return 实例列表；无实例时返回空列表
     * @throws IllegalArgumentException 服务名为空白时抛出
     * @throws RegistryException 查询失败时抛出（错误须可定位）
     */
    List<RegisteredInstance> instancesOf(String serviceName);

    /**
     * 读取某服务名的当前生效版本指针。
     *
     * @param serviceName 服务名；不可为空白
     * @return 当前生效版本；无指针时返回空
     * @throws IllegalArgumentException 服务名为空白时抛出
     * @throws RegistryException 读取失败时抛出（错误须可定位）
     */
    Optional<String> currentVersion(String serviceName);

    /**
     * 设定某服务名的当前生效版本指针。
     *
     * <p><b>幂等</b>：重复设定同一版本 SHALL 成功返回。
     *
     * @param serviceName 服务名；不可为空白
     * @param version     版本号；不可为空白
     * @throws IllegalArgumentException 参数非法时抛出
     * @throws RegistryException 设定失败时抛出（错误须可定位）
     */
    void publishVersion(String serviceName, String version);

    /**
     * 返回本实现声明的能力维度。
     *
     * @return 能力维度；不可为 {@code null}
     */
    PortCapability capability();

    /**
     * 注册中心端口的失败异常。
     *
     * <p><b>零技术栈</b>：本异常类型只携带字符串信息。
     */
    class RegistryException extends RuntimeException {

        /**
         * 以消息构造。
         *
         * @param message 错误消息；须可定位（指明实现标识与原因）
         */
        public RegistryException(String message) {
            super(message);
        }

        /**
         * 以消息与原因构造。
         *
         * @param message 错误消息；须可定位
         * @param cause   原因
         */
        public RegistryException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /**
     * 实例注册请求。
     *
     * @param serviceName  服务名；不可为空白
     * @param instanceId   实例标识；不可为空白
     * @param address      实例地址；不可为空白
     * @param metadata     实例元数据；缺省时视为空映射
     * @param heartbeatInterval 心跳间隔；缺省时视为实现方默认值
     */
    record InstanceRegistration(
            String serviceName,
            String instanceId,
            String address,
            java.util.Map<String, String> metadata,
            Duration heartbeatInterval) {

        /**
         * 规范化构造：校验必填字段、冻结元数据映射并去除首尾空白。
         *
         * @throws IllegalArgumentException 任一必填字段非法，
         *         或心跳间隔为负数时抛出
         */
        public InstanceRegistration {
            if (serviceName == null || serviceName.isBlank()) {
                throw new IllegalArgumentException("服务名不能为空");
            }
            if (instanceId == null || instanceId.isBlank()) {
                throw new IllegalArgumentException("实例标识不能为空");
            }
            if (address == null || address.isBlank()) {
                throw new IllegalArgumentException("实例地址不能为空");
            }
            if (heartbeatInterval != null && heartbeatInterval.isNegative()) {
                throw new IllegalArgumentException("心跳间隔不能为负数: " + heartbeatInterval);
            }
            serviceName = serviceName.trim();
            instanceId = instanceId.trim();
            address = address.trim();
            metadata = metadata == null ? java.util.Map.of() : java.util.Map.copyOf(metadata);
        }
    }

    /**
     * 已注册实例描述。
     *
     * @param serviceName    服务名；不可为空白
     * @param instanceId     实例标识；不可为空白
     * @param address        实例地址；不可为空白
     * @param metadata       实例元数据；缺省时视为空映射
     * @param registeredAt   注册时刻；不可为 {@code null}
     * @param lastHeartbeatAt 最近一次心跳时刻；不可为 {@code null}
     */
    record RegisteredInstance(
            String serviceName,
            String instanceId,
            String address,
            java.util.Map<String, String> metadata,
            Instant registeredAt,
            Instant lastHeartbeatAt) {

        /**
         * 规范化构造：校验必填字段并冻结元数据映射。
         *
         * @throws IllegalArgumentException 任一必填字段非法时抛出
         */
        public RegisteredInstance {
            if (serviceName == null || serviceName.isBlank()) {
                throw new IllegalArgumentException("服务名不能为空");
            }
            if (instanceId == null || instanceId.isBlank()) {
                throw new IllegalArgumentException("实例标识不能为空");
            }
            if (address == null || address.isBlank()) {
                throw new IllegalArgumentException("实例地址不能为空");
            }
            if (registeredAt == null) {
                throw new IllegalArgumentException("实例注册时刻不能为空");
            }
            if (lastHeartbeatAt == null) {
                throw new IllegalArgumentException("实例最近心跳时刻不能为空");
            }
            serviceName = serviceName.trim();
            instanceId = instanceId.trim();
            address = address.trim();
            metadata = metadata == null ? java.util.Map.of() : java.util.Map.copyOf(metadata);
        }

        /**
         * 判断实例在给定时刻是否已心跳超时。
         *
         * <p><b>为什么由实例自己判断</b>：
         * 「多久算超时」取决于注册时声明的心跳间隔与实例的历史抖动，
         * 只有注册中心自己知道。
         * 让调用方自己传一个阈值进来，会出现
         * 「调用方传 30 秒、注册中心按 90 秒判定」这类口径不一致 ——
         * 同一实例在不同调用方眼里健康状况不同。
         *
         * @param now             判定时刻；不可为 {@code null}
         * @param timeout         心跳超时阈值；不可为 {@code null}
         * @return 已超时返回 {@code true}
         * @throws IllegalArgumentException 参数非法时抛出
         */
        public boolean heartbeatExpired(Instant now, Duration timeout) {
            if (now == null) {
                throw new IllegalArgumentException("判定时刻不能为空");
            }
            if (timeout == null) {
                throw new IllegalArgumentException("心跳超时阈值不能为空");
            }
            return Duration.between(lastHeartbeatAt, now).compareTo(timeout) > 0;
        }
    }
}
