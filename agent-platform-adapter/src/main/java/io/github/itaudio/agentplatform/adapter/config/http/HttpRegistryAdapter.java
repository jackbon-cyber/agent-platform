package io.github.itaudio.agentplatform.adapter.config.http;

import io.github.itaudio.agentplatform.spec.PortImplementationIds;
import io.github.itaudio.agentplatform.spi.config.AiRegistryPort;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * HTTP 注册中心适配器 —— 注册中心端口的<b>生产实现</b>。
 *
 * <p><b>为什么走 HTTP 开放接口而不是厂商 SDK</b>：
 * 注册中心（Nacos / Eureka 等）都提供 HTTP 开放接口，
 * 而厂商 SDK 会把厂商类型拖进平台签名、并在各厂商之间形成不兼容的依赖面。
 * 走 HTTP 接口意味着「换注册中心只换一个基址与报文格式」，
 * 契约与调用方都不变。
 *
 * <p><b>协议形态</b>：
 * <ul>
 *   <li>注册实例：{@code POST {基址}/instance}</li>
 *   <li>注销实例：{@code DELETE {基址}/instance/{service}/{instanceId}}</li>
 *   <li>心跳：{@code PUT {基址}/instance/beat/{service}/{instanceId}}</li>
 *   <li>发现实例：{@code GET {基址}/instance/list/{service}}</li>
 *   <li>版本指针：{@code PUT {基址}/instance/version/{service}} 与
 *       {@code GET {基址}/instance/version/{service}}</li>
 * </ul>
 *
 * <p><b>心跳超时由适配器按注册时声明的间隔计算</b>：
 * 与降级实现同口径 —— 「多久算超时」是注册表自己的知识，
 * 不该由每个调用方各传一个阈值。
 *
 * <p><b>零第三方依赖</b>：只用 JDK 类型与 spi 契约。
 */
public final class HttpRegistryAdapter implements AiRegistryPort {

    /** 实现标识。 */
    public static final String IMPLEMENTATION_ID = PortImplementationIds.CONFIG_REGISTRY_HTTP;

    /** 端口标识。 */
    public static final String PORT_ID = AiRegistryPort.PORT_ID;

    /** 默认请求超时。 */
    public static final Duration DEFAULT_REQUEST_TIMEOUT = Duration.ofSeconds(5);

    /**
     * 心跳超时倍数 —— 超时阈值 = 心跳间隔 × 本倍数。
     */
    public static final long HEARTBEAT_TIMEOUT_MULTIPLIER = 3L;

    /** 注册中心基址。 */
    private final URI baseUri;

    /** 访问凭据；为空表示不需要凭据。 */
    private final String accessToken;

    /** 单次请求超时。 */
    private final Duration requestTimeout;

    /** HTTP 客户端。 */
    private final HttpClient httpClient;

    /** 服务名 + 实例标识 → 该实例的心跳超时阈值。 */
    private final ConcurrentMap<String, Duration> heartbeatTimeouts = new ConcurrentHashMap<>();

    /** 服务名 → 当前生效版本指针的本地镜像。 */
    private final ConcurrentMap<String, String> versionPointers = new ConcurrentHashMap<>();

    /**
     * 以基址构造。
     *
     * @param baseUri 注册中心基址；不可为 {@code null}
     */
    public HttpRegistryAdapter(String baseUri) {
        this(baseUri, null, DEFAULT_REQUEST_TIMEOUT);
    }

    /**
     * 以基址与凭据构造。
     *
     * @param baseUri     注册中心基址；不可为 {@code null}
     * @param accessToken 访问凭据；为空表示不需要凭据
     */
    public HttpRegistryAdapter(String baseUri, String accessToken) {
        this(baseUri, accessToken, DEFAULT_REQUEST_TIMEOUT);
    }

    /**
     * 以基址、凭据与超时构造。
     *
     * @param baseUri        注册中心基址；不可为 {@code null}
     * @param accessToken    访问凭据；为空表示不需要凭据
     * @param requestTimeout 单次请求超时；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public HttpRegistryAdapter(
            String baseUri, String accessToken, Duration requestTimeout) {
        if (baseUri == null || baseUri.isBlank()) {
            throw new IllegalArgumentException("注册中心基址不能为空");
        }
        if (requestTimeout == null) {
            throw new IllegalArgumentException("请求超时不能为空");
        }
        this.baseUri = URI.create(baseUri.trim());
        this.accessToken = accessToken;
        this.requestTimeout = requestTimeout;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(requestTimeout)
                .build();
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
        String body = String.join("&",
                "serviceName=" + encode(registration.serviceName()),
                "ip=" + encode(registration.address()),
                "port=" + encode(portOf(registration.address())),
                "instanceId=" + encode(registration.instanceId()));
        HttpRequest request = builder("/instance")
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();
        send(request, "注册实例 " + registration.instanceId());
        Duration timeout = timeoutOf(registration);
        heartbeatTimeouts.put(
                timeoutKey(registration.serviceName(), registration.instanceId()), timeout);
        Instant now = Instant.now();
        return new RegisteredInstance(
                registration.serviceName(),
                registration.instanceId(),
                registration.address(),
                registration.metadata(),
                now,
                now);
    }

    @Override
    public void deregister(String serviceName, String instanceId) {
        if (serviceName == null || serviceName.isBlank()) {
            throw new IllegalArgumentException("服务名不能为空");
        }
        if (instanceId == null || instanceId.isBlank()) {
            throw new IllegalArgumentException("实例标识不能为空");
        }
        HttpRequest request = builder("/instance/" + encode(serviceName) + "/" + encode(instanceId))
                .DELETE()
                .build();
        send(request, "注销实例 " + instanceId);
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
        HttpRequest request = builder("/instance/beat/" + encode(serviceName) + "/" + encode(instanceId))
                .PUT(HttpRequest.BodyPublishers.noBody())
                .build();
        HttpResponse<String> response = send(request, "心跳 " + instanceId);
        // 心跳只续期不注册 —— 服务端对未注册实例返回失败，
        // 这里把它转成契约级的异常，让调用方看到「心跳被拒绝」而非一次 IO 失败。
        if (!"ok".equalsIgnoreCase(response.body().trim())) {
            throw new RegistryException("心跳被拒绝: 服务 " + serviceName
                    + " 下未注册实例 " + instanceId + "，服务端应答: " + response.body());
        }
    }

    @Override
    public List<RegisteredInstance> discover(String serviceName) {
        if (serviceName == null || serviceName.isBlank()) {
            throw new IllegalArgumentException("服务名不能为空");
        }
        List<RegisteredInstance> all = instancesOf(serviceName);
        Instant now = Instant.now();
        List<RegisteredInstance> healthy = new ArrayList<>();
        for (RegisteredInstance instance : all) {
            Duration timeout = heartbeatTimeouts.getOrDefault(
                    timeoutKey(instance.serviceName(), instance.instanceId()),
                    DEFAULT_REQUEST_TIMEOUT.multipliedBy(HEARTBEAT_TIMEOUT_MULTIPLIER));
            if (!instance.heartbeatExpired(now, timeout)) {
                healthy.add(instance);
            }
        }
        return List.copyOf(healthy);
    }

    @Override
    public List<RegisteredInstance> instancesOf(String serviceName) {
        if (serviceName == null || serviceName.isBlank()) {
            throw new IllegalArgumentException("服务名不能为空");
        }
        HttpRequest request = builder("/instance/list/" + encode(serviceName)).GET().build();
        HttpResponse<String> response = send(request, "发现实例 " + serviceName);
        return parseInstances(response.body(), serviceName);
    }

    @Override
    public java.util.Optional<String> currentVersion(String serviceName) {
        if (serviceName == null || serviceName.isBlank()) {
            throw new IllegalArgumentException("服务名不能为空");
        }
        HttpRequest request = builder("/instance/version/" + encode(serviceName)).GET().build();
        HttpResponse<String> response = send(request, "读取版本指针 " + serviceName);
        String version = response.body().trim();
        if (version.isEmpty()) {
            return java.util.Optional.empty();
        }
        return java.util.Optional.of(version);
    }

    @Override
    public void publishVersion(String serviceName, String version) {
        if (serviceName == null || serviceName.isBlank()) {
            throw new IllegalArgumentException("服务名不能为空");
        }
        if (version == null || version.isBlank()) {
            throw new IllegalArgumentException("版本号不能为空");
        }
        HttpRequest request = builder("/instance/version/" + encode(serviceName))
                .header("Content-Type", "text/plain")
                .PUT(HttpRequest.BodyPublishers.ofString(version.trim(), StandardCharsets.UTF_8))
                .build();
        send(request, "设定版本指针 " + serviceName);
        versionPointers.put(serviceName.trim(), version.trim());
    }

    @Override
    public PortCapability capability() {
        return new PortCapability(Map.of(
                DEGRADED, "false",
                SUPPORTS_VERSION_POINTER, "true"));
    }

    /**
     * 构造带凭据的请求构造器。
     *
     * @param path 相对路径
     * @return 请求构造器
     */
    private HttpRequest.Builder builder(String path) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(resolve(path))
                .timeout(requestTimeout)
                .header("Accept", "application/json");
        if (accessToken != null && !accessToken.isBlank()) {
            builder.header("accessToken", accessToken);
        }
        return builder;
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
     * 发送请求并校验响应状态码。
     *
     * @param request 请求
     * @param action 动作描述（用于错误定位）
     * @return 响应
     * @throws RegistryException 请求失败时抛出（错误须可定位）
     */
    private HttpResponse<String> send(HttpRequest request, String action) {
        try {
            HttpResponse<String> response = httpClient.send(
                    request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new RegistryException(
                        "注册中心适配器 " + id() + " " + action + " 失败: 服务端返回状态码 "
                                + response.statusCode() + "，响应体: " + response.body());
            }
            return response;
        } catch (IOException exception) {
            throw new RegistryException(
                    "注册中心适配器 " + id() + " " + action + " 失败: " + exception.getMessage(),
                    exception);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new RegistryException(
                    "注册中心适配器 " + id() + " " + action + " 被中断", exception);
        }
    }

    /**
     * 解析实例列表响应体。
     *
     * @param body        响应体 JSON 文本
     * @param serviceName 服务名
     * @return 实例列表
     */
    static List<RegisteredInstance> parseInstances(String body, String serviceName) {
        List<RegisteredInstance> instances = new ArrayList<>();
        int hostsIndex = body.indexOf("\"hosts\"");
        String payload = hostsIndex < 0 ? body : body.substring(hostsIndex);
        int cursor = payload.indexOf('[');
        if (cursor < 0) {
            return instances;
        }
        int end = matchingBracket(payload, cursor);
        String entries = end < 0 ? payload.substring(cursor + 1) : payload.substring(cursor + 1, end);
        int index = 0;
        while (true) {
            int objectStart = entries.indexOf('{', index);
            if (objectStart < 0) {
                break;
            }
            int objectEnd = matchingBracket(entries, objectStart);
            if (objectEnd < 0) {
                break;
            }
            String entry = entries.substring(objectStart, objectEnd + 1);
            String instanceId = readString(entry, "instanceId");
            String address = readString(entry, "address");
            if (instanceId == null) {
                instanceId = readString(entry, "ip");
                if (address == null) {
                    address = instanceId;
                }
            }
            if (instanceId != null && !instanceId.isBlank()) {
                String registeredAt = readString(entry, "registeredAt");
                String lastHeartbeat = readString(entry, "lastHeartbeat");
                instances.add(new RegisteredInstance(
                        serviceName,
                        instanceId,
                        address == null ? "" : address,
                        Map.of(),
                        parseInstant(registeredAt),
                        parseInstant(lastHeartbeat)));
            }
            index = objectEnd + 1;
        }
        return List.copyOf(instances);
    }

    /**
     * 解析时刻文本。
     *
     * @param raw 原始文本
     * @return 时刻；无法解析时返回当前时刻
     */
    private static Instant parseInstant(String raw) {
        if (raw == null || raw.isBlank()) {
            return Instant.now();
        }
        try {
            return Instant.parse(raw);
        } catch (RuntimeException exception) {
            return Instant.now();
        }
    }

    /**
     * 从 JSON 文本中读出第一个指定键的字符串值。
     *
     * @param json JSON 文本
     * @param key  键名
     * @return 字符串值；未找到时返回 {@code null}
     */
    private static String readString(String json, String key) {
        String marker = "\"" + key + "\"";
        int keyIndex = json.indexOf(marker);
        if (keyIndex < 0) {
            return null;
        }
        int colonIndex = json.indexOf(':', keyIndex + marker.length());
        if (colonIndex < 0) {
            return null;
        }
        int quoteStart = json.indexOf('"', colonIndex);
        if (quoteStart < 0) {
            return null;
        }
        StringBuilder value = new StringBuilder();
        for (int index = quoteStart + 1; index < json.length(); index++) {
            char character = json.charAt(index);
            if (character == '\\' && index + 1 < json.length()) {
                value.append(json.charAt(index + 1));
                index++;
                continue;
            }
            if (character == '"') {
                return value.toString();
            }
            value.append(character);
        }
        return null;
    }

    /**
     * 找到与开括号配平的闭括号位置。
     *
     * @param text      文本
     * @param openIndex 开括号位置
     * @return 闭括号位置；未配平时返回 {@code -1}
     */
    private static int matchingBracket(String text, int openIndex) {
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
            } else if (character == '{' || character == '[') {
                depth++;
            } else if (character == '}' || character == ']') {
                depth--;
                if (depth == 0) {
                    return index;
                }
            }
        }
        return -1;
    }

    /**
     * 判定注册请求声明的心跳超时阈值。
     *
     * @param registration 注册请求
     * @return 超时阈值
     */
    private static Duration timeoutOf(InstanceRegistration registration) {
        Duration interval = registration.heartbeatInterval() == null
                ? DEFAULT_REQUEST_TIMEOUT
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

    /**
     * 从实例地址中取出端口部分。
     *
     * @param address 实例地址
     * @return 端口文本；无端口时返回 {@code "0"}
     */
    private static String portOf(String address) {
        int separator = address.lastIndexOf(':');
        if (separator < 0 || separator == address.length() - 1) {
            return "0";
        }
        return address.substring(separator + 1);
    }

    /**
     * 对报文参数做 URL 编码。
     *
     * @param raw 原始文本
     * @return 编码后文本
     */
    private static String encode(String raw) {
        return java.net.URLEncoder.encode(raw, StandardCharsets.UTF_8);
    }
}
