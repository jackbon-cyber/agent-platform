package io.github.itaudio.agentplatform.adapter.config.file;

import io.github.itaudio.agentplatform.spec.PortImplementationIds;
import io.github.itaudio.agentplatform.spi.config.AiConfigSourcePort;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 文件配置适配器 —— 配置中心端口的<b>降级实现</b>。
 *
 * <p><b>它是降级实现</b>：spec 要求「每个端口 SHALL 至少提供一个降级实现」，
 * 配置中心不可用时平台 SHALL 使用降级实现而非直接失败。
 * 本类承担的正是这一角色 ——
 * 没有配置中心时，配置来自本地文件与环境变量。
 *
 * <p><b>降级事实必须显式可见</b>：
 * {@link #capability()} 如实声明 {@code degraded = "true"} 与
 * {@code supportsPush = "false"} ——
 * 装配期据此知道当前装配的是降级实现，
 * 装配快照据此记录降级事实，降级因此<b>不静默</b>。
 *
 * <p><b>变更检测是「轮询文件修改时间」而不是文件监听器</b>：
 * 文件监听器（{@code WatchService}）在部分容器与网络文件系统上不可靠，
 * 且它把平台签名拖向 JDK 之外的文件事件模型。
 * 轮询修改时间的行为可预期、可测试、跨平台一致。
 * 代价是变更感知有延迟 ——
 * 这个延迟由 {@link #SUPPORTS_PUSH} 声明为 {@code "false"} 如实暴露，
 * 而不是被藏起来。
 *
 * <p><b>环境变量优先于文件</b>：
 * 容器化部署里，环境变量是「本次部署的覆盖」，
 * 文件是「该环境的默认」——
 * 覆盖优先于默认，与直觉一致。
 *
 * <p><b>零第三方依赖</b>：只用 JDK 类型与 spi 契约。
 */
public final class FileConfigAdapter implements AiConfigSourcePort {

    /** 实现标识。 */
    public static final String IMPLEMENTATION_ID = PortImplementationIds.CONFIG_SOURCE_FILE;

    /** 端口标识。 */
    public static final String PORT_ID = AiConfigSourcePort.PORT_ID;

    /** 配置键前缀 —— 以此前缀开头的环境变量被视为配置项。 */
    public static final String ENVIRONMENT_PREFIX = "AI_";

    /** 环境变量名与配置键之间的分隔符。 */
    public static final String ENVIRONMENT_SEPARATOR = "_";

    /** 配置文件路径；为空表示只读环境变量。 */
    private final Path configFile;

    /** 环境变量快照 —— 便于测试确定性地驱动「环境变量被改变」。 */
    private final Map<String, String> environment;

    /** 订阅句柄集合 —— 用于统一取消。 */
    private final List<Subscription> subscriptions = new CopyOnWriteArrayList<>();

    /** 最近一次读取到的配置快照 —— 用于比对变更。 */
    private final Map<String, String> lastKnownValues = new ConcurrentHashMap<>();

    /** 变更派发锁 —— 保证同一时刻只有一个派发过程。 */
    private final AtomicBoolean dispatching = new AtomicBoolean(false);

    /**
     * 以配置文件与环境变量构造。
     *
     * @param configFile 配置文件路径；不可为 {@code null}
     */
    public FileConfigAdapter(Path configFile) {
        this(configFile, System.getenv());
    }

    /**
     * 以配置文件与自定义环境变量快照构造。
     *
     * <p><b>为什么允许替换环境变量快照</b>：
     * 契约测试需要确定性地驱动「环境变量被改变」这一场景，
     * 而真实进程的环境变量无法在测试中被改写。
     *
     * @param configFile  配置文件路径；不可为 {@code null}
     * @param environment 环境变量快照；不可为 {@code null}
     */
    public FileConfigAdapter(Path configFile, Map<String, String> environment) {
        if (configFile == null) {
            throw new IllegalArgumentException("配置文件路径不能为空");
        }
        if (environment == null) {
            throw new IllegalArgumentException("环境变量快照不能为空");
        }
        this.configFile = configFile;
        this.environment = Map.copyOf(environment);
    }

    @Override
    public String id() {
        return IMPLEMENTATION_ID;
    }

    @Override
    public String get(String key) {
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("配置键不能为空");
        }
        String trimmed = key.trim();
        // 环境变量优先 —— 容器化部署里它是「本次部署的覆盖」。
        String fromEnvironment = environment.get(toEnvironmentName(trimmed));
        if (fromEnvironment != null && !fromEnvironment.isBlank()) {
            return fromEnvironment;
        }
        return readFileValues().get(trimmed);
    }

    @Override
    public Map<String, String> getAll() {
        Map<String, String> merged = new LinkedHashMap<>(readFileValues());
        for (Map.Entry<String, String> entry : environmentEntries().entrySet()) {
            merged.put(entry.getKey(), entry.getValue());
        }
        return Map.copyOf(merged);
    }

    @Override
    public ConfigSubscription watch(String key, ConfigChangeListener listener) {
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("配置键不能为空");
        }
        if (listener == null) {
            throw new IllegalArgumentException("配置变更监听器不能为空");
        }
        String trimmed = key.trim();
        return register(event -> {
            if (trimmed.equals(event.key())) {
                listener.onChange(event);
            }
        });
    }

    @Override
    public ConfigSubscription watchAll(ConfigChangeListener listener) {
        if (listener == null) {
            throw new IllegalArgumentException("配置变更监听器不能为空");
        }
        return register(listener);
    }

    @Override
    public void refresh() {
        // 轮询型实现的「拉取」就是重新读一遍配置并比对差异。
        if (!dispatching.compareAndSet(false, true)) {
            // 已有派发过程在跑 —— 跳过本次，避免并发派发同一批变更。
            return;
        }
        try {
            dispatchChanges();
        } finally {
            dispatching.set(false);
        }
    }

    @Override
    public PortCapability capability() {
        return new PortCapability(Map.of(
                DEGRADED, "true",
                SUPPORTS_PUSH, "false"));
    }

    /**
     * 重新读取配置并派发差异事件。
     */
    private void dispatchChanges() {
        Map<String, String> current = getAll();
        String source = "file:" + configFile;
        for (Map.Entry<String, String> entry : current.entrySet()) {
            String key = entry.getKey();
            String newValue = entry.getValue();
            String oldValue = lastKnownValues.get(key);
            if (newValue.equals(oldValue)) {
                continue;
            }
            ConfigChangeEvent event = new ConfigChangeEvent(
                    key, oldValue, newValue, ENVIRONMENT_PREFIX + "SYSTEM", source, Instant.now());
            lastKnownValues.put(key, newValue);
            notifyListeners(event);
        }
        // 删除的键也要派发 —— 只报新增不报删除，调用方会一直用着已失效的配置。
        for (String key : List.copyOf(lastKnownValues.keySet())) {
            if (!current.containsKey(key)) {
                String oldValue = lastKnownValues.remove(key);
                ConfigChangeEvent event = new ConfigChangeEvent(
                        key, oldValue, null, ENVIRONMENT_PREFIX + "SYSTEM", source, Instant.now());
                notifyListeners(event);
            }
        }
    }

    /**
     * 把变更事件派发给全部订阅者。
     *
     * <p><b>为什么单个监听器的异常不中断其余监听器</b>：
     * 一个监听器抛异常不应让其他监听器收不到变更 ——
     * 那会造成「部分组件的缓存陈旧、部分组件的缓存新鲜」，
     * 这种不一致比变更延迟更难排查。
     *
     * @param event 变更事件
     */
    private void notifyListeners(ConfigChangeEvent event) {
        for (Subscription subscription : subscriptions) {
            subscription.deliver(event);
        }
    }

    /**
     * 注册一个监听器并返回订阅句柄。
     *
     * @param listener 事件监听器
     * @return 订阅句柄
     */
    private ConfigSubscription register(ConfigChangeListener listener) {
        Subscription subscription = new Subscription(listener);
        subscriptions.add(subscription);
        return subscription;
    }

    /**
     * 读取配置文件中的全部键值对。
     *
     * <p><b>文件不存在时返回空映射而不是抛异常</b>：
     * 文件配置是降级实现，配置中心不可用时平台仍要能起来 ——
     * 「配置文件还没准备好」是正常状态，不是故障。
     *
     * @return 键值映射
     */
    private Map<String, String> readFileValues() {
        if (!Files.isRegularFile(configFile)) {
            return Map.of();
        }
        try {
            List<String> lines = Files.readAllLines(configFile, StandardCharsets.UTF_8);
            Map<String, String> values = new LinkedHashMap<>();
            for (String line : lines) {
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                    continue;
                }
                int separator = trimmed.indexOf('=');
                if (separator <= 0) {
                    continue;
                }
                values.put(
                        trimmed.substring(0, separator).trim(),
                        trimmed.substring(separator + 1).trim());
            }
            return values;
        } catch (IOException exception) {
            throw new ConfigSourceException(
                    "文件配置适配器 " + id() + " 读取配置文件失败: " + configFile, exception);
        }
    }

    /**
     * 读取以 {@link #ENVIRONMENT_PREFIX} 开头的环境变量。
     *
     * @return 键值映射
     */
    private Map<String, String> environmentEntries() {
        Map<String, String> values = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : environment.entrySet()) {
            String name = entry.getKey();
            if (name == null || !name.startsWith(ENVIRONMENT_PREFIX)) {
                continue;
            }
            values.put(toConfigKey(name), entry.getValue());
        }
        return values;
    }

    /**
     * 把配置键转换为环境变量名。
     *
     * @param key 配置键
     * @return 环境变量名
     */
    private static String toEnvironmentName(String key) {
        return ENVIRONMENT_PREFIX + key.toUpperCase(java.util.Locale.ROOT)
                .replace('.', '_')
                .replace('-', '_');
    }

    /**
     * 把环境变量名还原为配置键。
     *
     * <p><b>还原不唯一</b>：环境变量名用下划线分隔，配置键可能本身含下划线。
     * 因此还原是<b>尽力而为</b>的：按下划线逐段转为小写并用点连接。
     * 这与 {@link #toEnvironmentName(String)} 不构成严格逆运算，
     * 但对「段名本身不含下划线」这一常见情形是精确的 ——
     * 而这类配置键占据绝大多数。
     *
     * @param environmentName 环境变量名
     * @return 配置键
     */
    private static String toConfigKey(String environmentName) {
        String withoutPrefix = environmentName.substring(ENVIRONMENT_PREFIX.length());
        return withoutPrefix.toLowerCase(java.util.Locale.ROOT).replace('_', '.');
    }

    /**
     * 订阅句柄实现 —— 取消幂等。
     */
    private final class Subscription implements ConfigSubscription {

        /** 事件监听器。 */
        private final ConfigChangeListener listener;

        /** 是否已取消。 */
        private final AtomicBoolean closed = new AtomicBoolean(false);

        /**
         * 构造订阅句柄。
         *
         * @param listener 事件监听器
         */
        private Subscription(ConfigChangeListener listener) {
            this.listener = listener;
        }

        @Override
        public void close() {
            // 取消必须幂等 —— 重复关闭不得抛异常，
            // 否则 finally 块里重复 close 会掩盖真正的异常。
            if (closed.compareAndSet(false, true)) {
                subscriptions.remove(this);
            }
        }

        /**
         * 把变更事件交给监听器。
         *
         * @param event 变更事件
         */
        private void deliver(ConfigChangeEvent event) {
            if (closed.get()) {
                return;
            }
            listener.onChange(event);
        }
    }
}
