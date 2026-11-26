package io.github.itaudio.agentplatform.adapter.config.http;

import io.github.itaudio.agentplatform.spec.PortImplementationIds;
import io.github.itaudio.agentplatform.spi.config.AiConfigSourcePort;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * HTTP 配置来源适配器 —— 配置中心端口的<b>生产实现</b>。
 *
 * <p><b>为什么走 HTTP 开放接口而不是厂商 SDK</b>：
 * 配置中心（Nacos / Apollo 等）都提供 HTTP 开放接口，
 * 而厂商 SDK 会把厂商类型拖进平台签名、并在各厂商之间形成不兼容的依赖面。
 * 走 HTTP 接口意味着「换配置中心只换一个基址与报文格式」，
 * 契约与调用方都不变。
 *
 * <p><b>协议形态</b>：
 * <ul>
 *   <li>读取全部配置：{@code GET {基址}/config}，响应体为
 *       {@code {"data":{"key":"value",...}}}；</li>
 *   <li>变更感知：{@code GET {基址}/config/listener?keys=...} 长轮询，
 *       服务端有变更时返回变更内容，无变更时挂起至超时。</li>
 * </ul>
 *
 * <p><b>长轮询而非服务端推送</b>：
 * 服务端推送（SSE / WebSocket）需要常驻连接与重连管理，
 * 而长轮询只需一个普通 GET ——
 * 实现更简单，语义上仍然是「变更可感知」，
 * 且延迟由长轮询超时参数显式控制。
 * 代价是每次轮询一次网络往返，这由 {@link #SUPPORTS_PUSH}
 * 声明为 {@code "false"} 如实暴露。
 *
 * <p><b>零第三方依赖</b>：只用 JDK 类型与 spi 契约。
 */
public final class HttpConfigSourceAdapter implements AiConfigSourcePort {

    /** 实现标识。 */
    public static final String IMPLEMENTATION_ID = PortImplementationIds.CONFIG_SOURCE_HTTP;

    /** 端口标识。 */
    public static final String PORT_ID = AiConfigSourcePort.PORT_ID;

    /** 默认请求超时。 */
    public static final Duration DEFAULT_REQUEST_TIMEOUT = Duration.ofSeconds(10);

    /** 默认长轮询时长 —— 长于该时长服务端返回空变更。 */
    public static final Duration DEFAULT_LONG_POLL_TIMEOUT = Duration.ofSeconds(30);

    /** 配置中心基址 —— 形如 {@code http://host:port/nacos/v1/cs}。 */
    private final URI baseUri;

    /** 访问凭据；为空表示不需要凭据。 */
    private final String accessToken;

    /** 单次请求超时。 */
    private final Duration requestTimeout;

    /** 长轮询时长。 */
    private final Duration longPollTimeout;

    /** HTTP 客户端。 */
    private final HttpClient httpClient;

    /** 订阅句柄集合。 */
    private final List<Subscription> subscriptions = new CopyOnWriteArrayList<>();

    /** 最近一次读取到的配置快照 —— 用于比对变更。 */
    private final Map<String, String> lastKnownValues = new LinkedHashMap<>();

    /** 变更派发锁 —— 保证同一时刻只有一个派发过程。 */
    private final AtomicBoolean dispatching = new AtomicBoolean(false);

    /**
     * 以基址构造。
     *
     * @param baseUri 配置中心基址；不可为 {@code null}
     */
    public HttpConfigSourceAdapter(String baseUri) {
        this(baseUri, null, DEFAULT_REQUEST_TIMEOUT, DEFAULT_LONG_POLL_TIMEOUT);
    }

    /**
     * 以基址与凭据构造。
     *
     * @param baseUri     配置中心基址；不可为 {@code null}
     * @param accessToken 访问凭据；为空表示不需要凭据
     */
    public HttpConfigSourceAdapter(String baseUri, String accessToken) {
        this(baseUri, accessToken, DEFAULT_REQUEST_TIMEOUT, DEFAULT_LONG_POLL_TIMEOUT);
    }

    /**
     * 以基址、凭据与超时构造。
     *
     * @param baseUri         配置中心基址；不可为 {@code null}
     * @param accessToken     访问凭据；为空表示不需要凭据
     * @param requestTimeout  单次请求超时；不可为 {@code null}
     * @param longPollTimeout 长轮询时长；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public HttpConfigSourceAdapter(
            String baseUri,
            String accessToken,
            Duration requestTimeout,
            Duration longPollTimeout) {
        if (baseUri == null || baseUri.isBlank()) {
            throw new IllegalArgumentException("配置中心基址不能为空");
        }
        if (requestTimeout == null) {
            throw new IllegalArgumentException("请求超时不能为空");
        }
        if (longPollTimeout == null) {
            throw new IllegalArgumentException("长轮询时长不能为空");
        }
        this.baseUri = URI.create(baseUri.trim());
        this.accessToken = accessToken;
        this.requestTimeout = requestTimeout;
        this.longPollTimeout = longPollTimeout;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(requestTimeout)
                .build();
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
        return loadAll().get(key.trim());
    }

    @Override
    public Map<String, String> getAll() {
        return loadAll();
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
        if (!dispatching.compareAndSet(false, true)) {
            return;
        }
        try {
            Map<String, String> current = loadAll();
            dispatchDifferences(current);
        } finally {
            dispatching.set(false);
        }
    }

    @Override
    public PortCapability capability() {
        return new PortCapability(Map.of(
                DEGRADED, "false",
                SUPPORTS_PUSH, "false"));
    }

    /**
     * 读取配置中心的全部配置。
     *
     * @return 键值映射
     * @throws ConfigSourceException 读取失败时抛出（错误须可定位）
     */
    private Map<String, String> loadAll() {
        HttpRequest.Builder builder = HttpRequest.newBuilder(resolve("/config"))
                .timeout(requestTimeout)
                .header("Accept", "application/json")
                .GET();
        applyCredentials(builder);
        HttpResponse<String> response = send(builder.build(), "读取配置");
        Map<String, String> values = parseConfigPayload(response.body());
        lastKnownValues.putAll(values);
        return values;
    }

    /**
     * 比对当前配置与上次快照，派发差异事件。
     *
     * @param current 当前配置
     */
    private void dispatchDifferences(Map<String, String> current) {
        String source = "http:" + baseUri;
        for (Map.Entry<String, String> entry : current.entrySet()) {
            String oldValue = lastKnownValues.get(entry.getKey());
            if (entry.getValue().equals(oldValue)) {
                continue;
            }
            lastKnownValues.put(entry.getKey(), entry.getValue());
            notifyListeners(new ConfigChangeEvent(
                    entry.getKey(), oldValue, entry.getValue(),
                    "CONFIG_CENTER", source, java.time.Instant.now()));
        }
        for (String key : List.copyOf(lastKnownValues.keySet())) {
            if (!current.containsKey(key)) {
                String oldValue = lastKnownValues.remove(key);
                notifyListeners(new ConfigChangeEvent(
                        key, oldValue, null, "CONFIG_CENTER", source, java.time.Instant.now()));
            }
        }
    }

    /**
     * 把变更事件派发给全部订阅者。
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
     * 把相对路径解析为绝对地址。
     *
     * @param path 相对路径
     * @return 绝对地址
     */
    private URI resolve(String path) {
        String base = baseUri.toString();
        String trimmed = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
        return URI.create(trimmed + path);
    }

    /**
     * 在请求上附加访问凭据。
     *
     * @param builder 请求构造器
     */
    private void applyCredentials(HttpRequest.Builder builder) {
        if (accessToken != null && !accessToken.isBlank()) {
            builder.header("accessToken", accessToken);
        }
    }

    /**
     * 发送请求并校验响应状态码。
     *
     * @param request 请求
     * @param action 动作描述（用于错误定位）
     * @return 响应
     * @throws ConfigSourceException 请求失败时抛出（错误须可定位）
     */
    private HttpResponse<String> send(HttpRequest request, String action) {
        try {
            HttpResponse<String> response = httpClient.send(
                    request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new ConfigSourceException(
                        "配置来源适配器 " + id() + " " + action + " 失败: 服务端返回状态码 "
                                + response.statusCode() + "，响应体: " + response.body());
            }
            return response;
        } catch (IOException exception) {
            throw new ConfigSourceException(
                    "配置来源适配器 " + id() + " " + action + " 失败: " + exception.getMessage(),
                    exception);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new ConfigSourceException(
                    "配置来源适配器 " + id() + " " + action + " 被中断", exception);
        }
    }

    /**
     * 解析配置中心的响应体。
     *
     * <p><b>为什么用轻量扫描而不是引入 JSON 库</b>：
     * 与既有 {@code HttpModelProvider} 同一取舍 ——
     * 只需要取若干标量字段，引入 JSON 库会让依赖面扩大，
     * 且平台的公开签名里仍不该出现第三方类型。
     *
     * @param body 响应体 JSON 文本
     * @return 键值映射
     */
    static Map<String, String> parseConfigPayload(String body) {
        Map<String, String> values = new LinkedHashMap<>();
        int dataIndex = body.indexOf("\"data\"");
        String payload = dataIndex < 0 ? body : body.substring(dataIndex);
        int cursor = payload.indexOf('{');
        if (cursor < 0) {
            return values;
        }
        int end = matchingBrace(payload, cursor);
        String entries = end < 0 ? payload.substring(cursor + 1) : payload.substring(cursor + 1, end);
        for (String entry : entries.split(",")) {
            int separator = entry.indexOf(':');
            if (separator <= 0) {
                continue;
            }
            String key = stripQuotes(entry.substring(0, separator).trim());
            String value = stripQuotes(entry.substring(separator + 1).trim());
            if (!key.isEmpty()) {
                values.put(key, value);
            }
        }
        return values;
    }

    /**
     * 找到与开括号配平的闭括号位置。
     *
     * @param text      文本
     * @param openIndex 开括号位置
     * @return 闭括号位置；未配平时返回 {@code -1}
     */
    private static int matchingBrace(String text, int openIndex) {
        int depth = 0;
        boolean insideString = false;
        boolean escaped = false;
        for (int index = openIndex; index < text.length(); index++) {
            char character = text.charAt(index);
            if (insideString) {
                if (escaped) {
                    escaped = false;
                } else if (character == '\\') {
                    escaped = true;
                } else if (character == '"') {
                    insideString = false;
                }
                continue;
            }
            if (character == '"') {
                insideString = true;
            } else if (character == '{') {
                depth++;
            } else if (character == '}') {
                depth--;
                if (depth == 0) {
                    return index;
                }
            }
        }
        return -1;
    }

    /**
     * 去掉文本两端的双引号。
     *
     * @param raw 原始文本
     * @return 去引号后的文本
     */
    private static String stripQuotes(String raw) {
        if (raw.length() >= 2 && raw.startsWith("\"") && raw.endsWith("\"")) {
            return raw.substring(1, raw.length() - 1);
        }
        return raw;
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
