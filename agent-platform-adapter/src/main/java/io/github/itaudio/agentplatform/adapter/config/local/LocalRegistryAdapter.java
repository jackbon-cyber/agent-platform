package io.github.itaudio.agentplatform.adapter.config.local;

import io.github.itaudio.agentplatform.spec.PortImplementationIds;
import io.github.itaudio.agentplatform.spi.config.AiRegistryPort;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * 本地注册表适配器 —— 注册中心端口的<b>降级实现</b>。
 *
 * <p><b>它是降级实现</b>：spec 要求「每个端口 SHALL 至少提供一个降级实现」，
 * 注册中心不可用时平台 SHALL 使用降级实现而非直接失败。
 * 本类承担的正是这一角色 ——
 * 没有注册中心时，服务实例登记在本进程内，平台仍能完成寻址。
 *
 * <p><b>降级事实必须显式可见</b>：
 * {@link #capability()} 如实声明 {@code degraded = "true"} ——
 * 装配期据此知道当前装配的是降级实现，
 * 装配快照据此记录降级事实，降级因此<b>不静默</b>。
 *
 * <p><b>心跳超时的判定权在本实现</b>：
 * 「多久算超时」取决于注册时声明的心跳间隔，
 * 只有注册表自己知道 ——
 * 调用方各自传阈值进来会出现口径不一致。
 *
 * <p><b>零第三方依赖</b>：只用 JDK 类型与 spi 契约。
 */
public final class LocalRegistryAdapter implements AiRegistryPort {

    /** 实现标识。 */
    public static final String IMPLEMENTATION_ID = PortImplementationIds.CONFIG_REGISTRY_LOCAL;

    /** 端口标识。 */
    public static final String PORT_ID = AiRegistryPort.PORT_ID;

    /** 默认心跳超时 —— 未声明心跳间隔时使用。 */
    public static final Duration DEFAULT_HEARTBEAT_TIMEOUT = Duration.ofSeconds(90);

    /** 默认心跳间隔 —— 注册时未声明时使用。 */
    public static final Duration DEFAULT_HEARTBEAT_INTERVAL = Duration.ofSeconds(30);

    /**
     * 心跳超时倍数 —— 超时阈值 = 心跳间隔 × 本倍数。
     */
    public static final long HEARTBEAT_TIMEOUT_MULTIPLIER = 3L;

    /** 服务名 → 该服务下的实例表，保持注册顺序。 */
    private final ConcurrentMap<String, Map<String, RegisteredInstance>> instancesByService =
            new ConcurrentHashMap<>();

    /** 服务名 + 实例标识 → 该实例的心跳超时阈值。 */
    private final ConcurrentMap<String, Duration> heartbeatTimeouts = new ConcurrentHashMap<>();

    /** 服务名 → 当前生效版本指针。 */
    private final ConcurrentMap<String, String> versionPointers = new ConcurrentHashMap<>();

    /** 判定「此刻」的时钟 —— 便于测试确定性地驱动心跳超时。 */
    private final java.util.function.Supplier<Instant> clock;

    /**
     * 以系统时钟构造。
     */
    public LocalRegistryAdapter() {
        this(Instant::now);
    }

    /**
     * 以自定义时钟构造。
     *
     * @param clock 时刻来源；不可为 {@code null}
     */
    public LocalRegistryAdapter(java.util.function.Supplier<Instant> clock) {
        if (clock == null) {
            throw new IllegalArgumentException("时钟来源不能为空");
        }
        this.clock = clock;
    }

    @Override
    public String id() {
        return IMPLEMENTATION_ID;
    }

    @Override
    public RegisteredInstance register(InstanceRegistration registration) {
        if (registration == null) {
            throw new IllegalArgumentException("实例注册请求不能为空");
        }
        Instant now = clock.get();
        RegisteredInstance instance = new RegisteredInstance(
                registration.serviceName(),
                registration.instanceId(),
                registration.address(),
                registration.metadata(),
                now,
                now);
        // 幂等 —— 同一 (服务名, 实例标识) 重复注册更新既有注册项，
        // 因为实例重启后以相同标识重新注册是常态，不是异常。
        instancesByService
                .computeIfAbsent(registration.serviceName(), ignored -> new LinkedHashMap<>())
                .put(registration.instanceId(), instance);
        heartbeatTimeouts.put(timeoutKey(registration.serviceName(), registration.instanceId()),
                timeoutOf(registration));
        return instance;
    }

    @Override
    public void deregister(String serviceName, String instanceId) {
        if (serviceName == null || serviceName.isBlank()) {
            throw new IllegalArgumentException("服务名不能为空");
        }
        if (instanceId == null || instanceId.isBlank()) {
            throw new IllegalArgumentException("实例标识不能为空");
        }
        Map<String, RegisteredInstance> instances = instancesByService.get(serviceName);
        if (instances == null) {
            // 幂等 —— 注销不存在的实例不得抛异常。
            return;
        }
        instances.remove(instanceId);
        heartbeatTimeouts.remove(timeoutKey(serviceName, instanceId));
    }

    @Override
    public void heartbeat(String serviceName, String instanceId) {
        if (serviceName == null || serviceName.isBlank()) {
            throw new IllegalArgumentException("服务名不能为空");
        }
        if (instanceId == null || instanceId.isBlank()) {
            throw new IllegalArgumentException("实例标识不能为空");
        }
        Map<String, RegisteredInstance> instances = instancesByService.get(serviceName);
        RegisteredInstance instance = instances == null ? null : instances.get(instanceId);
        if (instance == null) {
            // 心跳只续期，不注册 ——
            // 对未注册实例的心跳必须被拒绝，
            // 否则一个忘记注册就持续发心跳的实例会「活着」却无法被发现。
            throw new RegistryException("心跳被拒绝: 服务 " + serviceName
                    + " 下未注册实例 " + instanceId);
        }
        instances.put(instanceId, new RegisteredInstance(
                instance.serviceName(),
                instance.instanceId(),
                instance.address(),
                instance.metadata(),
                instance.registeredAt(),
                clock.get()));
    }

    @Override
    public List<RegisteredInstance> discover(String serviceName) {
        if (serviceName == null || serviceName.isBlank()) {
            throw new IllegalArgumentException("服务名不能为空");
        }
        Map<String, RegisteredInstance> instances = instancesByService.get(serviceName);
        if (instances == null) {
            return List.of();
        }
        Instant now = clock.get();
        List<RegisteredInstance> healthy = new ArrayList<>();
        for (RegisteredInstance instance : instances.values()) {
            if (!instance.heartbeatExpired(now, timeoutOf(instance))) {
                healthy.add(instance);
            }
        }
        healthy.sort(Comparator.comparing(RegisteredInstance::registeredAt)
                .thenComparing(RegisteredInstance::instanceId));
        return List.copyOf(healthy);
    }

    @Override
    public List<RegisteredInstance> instancesOf(String serviceName) {
        if (serviceName == null || serviceName.isBlank()) {
            throw new IllegalArgumentException("服务名不能为空");
        }
        Map<String, RegisteredInstance> instances = instancesByService.get(serviceName);
        if (instances == null) {
            return List.of();
        }
        List<RegisteredInstance> all = new ArrayList<>(instances.values());
        all.sort(Comparator.comparing(RegisteredInstance::registeredAt)
                .thenComparing(RegisteredInstance::instanceId));
        return List.copyOf(all);
    }

    @Override
    public java.util.Optional<String> currentVersion(String serviceName) {
        if (serviceName == null || serviceName.isBlank()) {
            throw new IllegalArgumentException("服务名不能为空");
        }
        return java.util.Optional.ofNullable(versionPointers.get(serviceName.trim()));
    }

    @Override
    public void publishVersion(String serviceName, String version) {
        if (serviceName == null || serviceName.isBlank()) {
            throw new IllegalArgumentException("服务名不能为空");
        }
        if (version == null || version.isBlank()) {
            throw new IllegalArgumentException("版本号不能为空");
        }
        // 幂等 —— 重复设定同一版本成功返回。
        versionPointers.put(serviceName.trim(), version.trim());
    }

    @Override
    public PortCapability capability() {
        return new PortCapability(Map.of(
                DEGRADED, "true",
                SUPPORTS_VERSION_POINTER, "true"));
    }

    /**
     * 判定实例的心跳超时阈值。
     *
     * <p><b>阈值 = 心跳间隔的 3 倍</b>：
     * 严格等于间隔会让一次网络抖动就误判实例失联；
     * 而间隔的倍数过大则会让真正崩溃的实例长时间被当作健康 ——
     * 调用方会拿到一个已死的地址。3 倍是「容忍两次抖动、第三次才算失联」的常见取值。
     *
     * @param instance 实例描述
     * @return 超时阈值
     */
    private Duration timeoutOf(RegisteredInstance instance) {
        return heartbeatTimeouts.getOrDefault(
                timeoutKey(instance.serviceName(), instance.instanceId()),
                DEFAULT_HEARTBEAT_TIMEOUT);
    }

    /**
     * 判定注册请求声明的心跳超时阈值。
     *
     * @param registration 注册请求
     * @return 超时阈值
     */
    private static Duration timeoutOf(InstanceRegistration registration) {
        Duration interval = registration.heartbeatInterval() == null
                ? DEFAULT_HEARTBEAT_INTERVAL
                : registration.heartbeatInterval();
        return interval.multipliedBy(HEARTBEAT_TIMEOUT_MULTIPLIER);
    }

    /**
     * 构造心跳超时阈值的索引键。
     *
     * @param serviceName 服务名
     * @param instanceId  实例标识
     * @return 索引键
     */
    private static String timeoutKey(String serviceName, String instanceId) {
        return serviceName + "/" + instanceId;
    }
}
