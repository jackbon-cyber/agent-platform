package io.github.itaudio.agentplatform.plugin.deploy;

import io.github.itaudio.agentplatform.spi.governance.AgentRegistryClient;
import io.github.itaudio.agentplatform.spi.governance.AgentShare;
import io.github.itaudio.agentplatform.spi.governance.AgentVersion;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 基于真实 HTTP 的注册中心客户端 —— 对接运行中的 {@code agent-platform-server}。
 *
 * <p><b>为什么需要它</b>：{@code agent:deploy} 发生在<b>构建机</b>上，
 * 而平台是一个<b>独立进程</b>。构建机与平台之间只有网络。
 * 因此「deploy 真调平台」必须有一条真实 HTTP 通道。
 *
 * <p><b>依赖的是契约而非实现</b>：本类实现 {@link AgentRegistryClient} SPI，
 * 插件侧只依赖接口 —— 换成进程内实现（本地开发）时插件代码不改。
 *
 * <p><b>凭据真被用上</b>：{@code Authorization} 头带上解析出来的平台令牌。
 * 令牌<b>绝不</b>出现在日志、异常消息与请求体里。
 *
 * <p><b>零 Spring 依赖</b>：只用 JDK 的 {@link HttpClient} 与 Jackson ——
 * 插件的运行时由 Maven 提供，不能假设工程里有 Spring。
 */
public final class HttpAgentRegistryClient implements AgentRegistryClient {

    /** 平台基地址。 */
    private final String baseUrl;

    /** 平台鉴权凭据。 */
    private final RepositoryCredentials credentials;

    /** HTTP 客户端。 */
    private final HttpClient httpClient;

    /** 请求超时。 */
    private final Duration requestTimeout;

    /**
     * JSON 映射器。
     *
     * <p><b>为什么不用 {@code JavaTimeModule}</b>：Maven 插件的运行时由 Maven 本身提供，
     * 插件不应假设 classpath 上有 {@code jackson-datatype-jsr310}。
     * 为此多引一个依赖，不如自己按 ISO-8601 解析时间戳 ——
     * 平台返回的 {@code publishedAt} 形态是确定的（{@code yyyy-MM-dd'T'HH:mm:ss[.SSSSSSSSS]Z}）。
     */
    private static final ObjectMapper MAPPER = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .registerModule(new com.fasterxml.jackson.databind.module.SimpleModule()
                    .addDeserializer(java.time.Instant.class, new InstantDeserializer()));

    /**
     * 构造客户端。
     *
     * @param baseUrl     平台基地址
     * @param credentials 平台鉴权凭据
     */
    public HttpAgentRegistryClient(String baseUrl, RepositoryCredentials credentials) {
        this(baseUrl, credentials, Duration.ofSeconds(60));
    }

    /**
     * 构造客户端。
     *
     * @param baseUrl        平台基地址
     * @param credentials    平台鉴权凭据
     * @param requestTimeout 请求超时
     */
    public HttpAgentRegistryClient(
            String baseUrl,
            RepositoryCredentials credentials,
            Duration requestTimeout) {
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new IllegalArgumentException("平台地址不能为空");
        }
        if (credentials == null) {
            throw new IllegalArgumentException("平台鉴权凭据不能为空");
        }
        String trimmed = baseUrl.trim();
        this.baseUrl = trimmed.endsWith("/")
                ? trimmed.substring(0, trimmed.length() - 1)
                : trimmed;
        this.credentials = credentials;
        this.requestTimeout = requestTimeout;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(15))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
    }

    @Override
    public AgentVersion publish(PublishRequest request) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("agentName", request.agentName());
        body.put("version", request.version());
        body.put("specYaml", request.specYaml());
        body.put("owner", request.owner());
        body.put("actor", request.actor());
        return readAgentVersion(post("/api/v1/agents", body));
    }

    @Override
    public AgentVersion rollback(String agentName, String version, String actor) {
        return readAgentVersion(post("/api/v1/agents/" + encode(agentName) + "/rollback",
                Map.of("version", version, "actor", actor)));
    }

    @Override
    public AgentVersion archive(String agentName, String version, String actor) {
        return readAgentVersion(post("/api/v1/agents/" + encode(agentName) + "/archive",
                Map.of("version", version, "actor", actor)));
    }

    @Override
    public List<AgentVersion> versions(String agentName) {
        AgentVersion[] parsed = readAgentVersions(get("/api/v1/agents/" + encode(agentName) + "/versions"));
        List<AgentVersion> result = new ArrayList<>(parsed.length);
        for (AgentVersion version : parsed) {
            result.add(version);
        }
        return List.copyOf(result);
    }

    @Override
    public Optional<AgentVersion> currentVersion(String agentName) {
        // <b>为什么 404 是「空」而不是「平台不可达」</b>：
        // 「该智能体尚未在平台登记」是一个**正常的业务状态**（比如首次发布前），
        // 而不是平台故障。把它抛成异常，会让「查一下平台上有没有这个智能体」
        // 这种只读探查动作变成一次失败调用 —— 调用方无法区分
        // 「平台挂了」与「平台好好的，只是没这个智能体」。
        String path = "/api/v1/agents/" + encode(agentName) + "/current";
        HttpResponse<String> response = send(
                HttpRequest.newBuilder()
                        .uri(URI.create(baseUrl + path))
                        .timeout(requestTimeout)
                        .header("Authorization", authorizationHeader())
                        .GET()
                        .build(),
                path);
        if (response.statusCode() == 404) {
            return Optional.empty();
        }
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new RegistryUnavailableException(
                    "平台返回 HTTP " + response.statusCode() + ": " + path);
        }
        return Optional.of(readAgentVersion(response.body()));
    }

    @Override
    public AgentShare share(String agentName, String version, String grantee, String actor) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("version", version);
        body.put("grantee", grantee);
        body.put("actor", actor);
        String json = post("/api/v1/agents/" + encode(agentName) + "/shares", body);
        try {
            return MAPPER.readValue(json, AgentShare.class);
        } catch (com.fasterxml.jackson.core.JsonProcessingException exception) {
            throw new RegistryUnavailableException(
                    "平台返回的共享关系无法解析: " + json, exception);
        }
    }

    /**
     * 发起 GET 请求。
     *
     * @param path 路径
     * @return 响应正文
     */
    private String get(String path) {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + path))
                .timeout(requestTimeout)
                .header("Authorization", authorizationHeader())
                .GET()
                .build();
        HttpResponse<String> response = send(request, path);
        if (response.statusCode() == 404) {
            throw new RegistryUnavailableException(
                    "平台返回 404: " + path + "（智能体尚未登记，或该路径不存在）");
        }
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new RegistryUnavailableException(
                    "平台返回 HTTP " + response.statusCode() + ": " + path);
        }
        return response.body();
    }

    /**
     * 发起 POST 请求。
     *
     * @param path 路径
     * @param body 请求体
     * @return 响应正文
     */
    private String post(String path, Map<String, Object> body) {
        String payload;
        try {
            payload = MAPPER.writeValueAsString(body);
        } catch (com.fasterxml.jackson.core.JsonProcessingException exception) {
            throw new RegistryUnavailableException("请求体序列化失败", exception);
        }
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + path))
                .timeout(requestTimeout)
                .header("Authorization", authorizationHeader())
                .header("Content-Type", "application/json; charset=UTF-8")
                .POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> response = send(request, path);
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new RegistryUnavailableException(
                    "平台返回 HTTP " + response.statusCode() + ": " + path
                            + "（响应体: " + response.body() + "）");
        }
        return response.body();
    }

    /**
     * 发送请求并把传输层失败翻译成可诊断的异常。
     *
     * @param request 请求
     * @param path   路径（用于错误消息）
     * @return 响应
     */
    private HttpResponse<String> send(HttpRequest request, String path) {
        try {
            return httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException exception) {
            throw new RegistryUnavailableException(
                    "访问平台注册中心失败: " + baseUrl + path
                            + "（平台不可达或连接被拒）。请检查平台地址与网络连通性。",
                    exception);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new RegistryUnavailableException(
                    "访问平台注册中心被中断: " + baseUrl + path, exception);
        }
    }

    /**
     * 构造鉴权头 —— 用户名 + 密码按 Basic，令牌按 Bearer。
     *
     * @return 鉴权头值
     */
    private String authorizationHeader() {
        String username = credentials.username();
        if (username == null || username.isBlank()) {
            return "Bearer " + credentials.secret();
        }
        String raw = username + ":" + credentials.secret();
        return "Basic " + Base64.getEncoder().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * 解析版本实体。
     *
     * @param json JSON 文本
     * @return 版本实体
     */
    private static AgentVersion readAgentVersion(String json) {
        try {
            return MAPPER.readValue(json, AgentVersion.class);
        } catch (com.fasterxml.jackson.core.JsonProcessingException exception) {
            throw new RegistryUnavailableException(
                    "平台返回的版本实体无法解析: " + json, exception);
        }
    }

    /**
     * 解析版本实体数组。
     *
     * @param json JSON 文本
     * @return 版本实体数组
     */
    private static AgentVersion[] readAgentVersions(String json) {
        try {
            return MAPPER.readValue(json, AgentVersion[].class);
        } catch (com.fasterxml.jackson.core.JsonProcessingException exception) {
            throw new RegistryUnavailableException(
                    "平台返回的版本列表无法解析: " + json, exception);
        }
    }

    /**
     * URL 编码路径片段。
     *
     * @param value 原始值
     * @return 编码结果
     */
    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    /**
     * {@link java.time.Instant} 的反序列化器 —— 按 ISO-8601 解析平台返回的时间戳。
     *
     * <p><b>为什么自己写而不用 Jackson 的 JavaTimeModule</b>：
     * Maven 插件运行在 Maven 自身的 classpath 上，
     * {@code jackson-datatype-jsr310} 不保证在那里 —— 插件不应假设它存在。
     *
     * <p><b>为什么不能用 {@code Instant.parse} 直接搞定</b>：
     * {@code Instant.parse} 能处理纳秒，但平台在某些序列化路径下会给出
     * 形如 {@code 2026-11-12T06:49:05.942219600Z} 的值 ——
     * 这一点 {@code Instant.parse} 支持，真正的问题是缺 {@code JavaTimeModule}
     * 时 Jackson 根本不会把字符串交给 JDK。
     * 本类只做一件事：把字符串交给 {@code Instant.parse}，
     * 并在解析失败时给出可定位的错误。
     */
    private static final class InstantDeserializer
            extends com.fasterxml.jackson.databind.JsonDeserializer<java.time.Instant> {

        @Override
        public java.time.Instant deserialize(
                com.fasterxml.jackson.core.JsonParser parser,
                com.fasterxml.jackson.databind.DeserializationContext context)
                throws java.io.IOException {
            String text = parser.getValueAsString();
            if (text == null || text.isBlank()) {
                return null;
            }
            try {
                return java.time.Instant.parse(text);
            } catch (java.time.format.DateTimeParseException exception) {
                throw new com.fasterxml.jackson.databind.exc.InvalidFormatException(
                        parser,
                        "平台返回的时间戳不是合法的 ISO-8601 时刻: " + text,
                        text,
                        java.time.Instant.class);
            }
        }
    }
}
