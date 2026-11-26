package io.github.itaudio.agentplatform.adapter.memory.mem0;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * mem0 的 HTTP 客户端实现 —— 真实的请求/响应模型、认证头与错误映射。
 *
 * <p><b>为什么用 JDK 内置的 {@link HttpClient}</b>：不引入额外 HTTP 依赖，
 * 也避免在 adapter 的公开 API 上出现第三方 HTTP 类型。
 *
 * <p><b>认证</b>：mem0 的服务接口使用 API Key —— 请求头 {@code Authorization: Bearer <apiKey>}。
 *
 * <p><b>错误映射</b>：
 * <ul>
 *   <li>HTTP 2xx → 正常返回；</li>
 *   <li>HTTP 401 / 403 → 认证/授权失败；</li>
 *   <li>HTTP 4xx → 请求非法；</li>
 *   <li>HTTP 5xx → 服务端故障；</li>
 *   <li>网络中断 / 超时 → 传输失败。</li>
 * </ul>
 * 全部映射为 {@link Mem0EpisodicStore.Mem0ClientException} ——
 * 该异常类型不含任何技术栈类型。
 */
public final class Mem0HttpClient implements Mem0EpisodicStore.Mem0Client {

    /** 服务基址，例如 {@code http://mem0.internal:8000}。 */
    private final URI baseUri;

    /** API Key。 */
    private final String apiKey;

    /** HTTP 客户端。 */
    private final HttpClient httpClient;

    /** 请求超时。 */
    private final Duration requestTimeout;

    /** JSON 编解码器 —— 由调用方注入（避免在此暴露第三方 JSON 类型）。 */
    private final JsonCodec jsonCodec;

    /**
     * 创建 mem0 HTTP 客户端。
     *
     * @param baseUri       服务基址；不可为 {@code null}
     * @param apiKey        API Key；不可为空白
     * @param jsonCodec     JSON 编解码器；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public Mem0HttpClient(URI baseUri, String apiKey, JsonCodec jsonCodec) {
        this(baseUri, apiKey, jsonCodec, HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build(), Duration.ofSeconds(30));
    }

    /**
     * 创建 mem0 HTTP 客户端。
     *
     * @param baseUri        服务基址；不可为 {@code null}
     * @param apiKey         API Key；不可为空白
     * @param jsonCodec      JSON 编解码器；不可为 {@code null}
     * @param httpClient     HTTP 客户端；不可为 {@code null}
     * @param requestTimeout 请求超时；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public Mem0HttpClient(
            URI baseUri,
            String apiKey,
            JsonCodec jsonCodec,
            HttpClient httpClient,
            Duration requestTimeout) {
        if (baseUri == null) {
            throw new IllegalArgumentException("mem0 服务基址不能为空");
        }
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalArgumentException("mem0 API Key 不能为空");
        }
        if (jsonCodec == null) {
            throw new IllegalArgumentException("JSON 编解码器不能为空");
        }
        if (httpClient == null) {
            throw new IllegalArgumentException("HTTP 客户端不能为空");
        }
        if (requestTimeout == null) {
            throw new IllegalArgumentException("请求超时不能为空");
        }
        this.baseUri = baseUri;
        this.apiKey = apiKey.trim();
        this.jsonCodec = jsonCodec;
        this.httpClient = httpClient;
        this.requestTimeout = requestTimeout;
    }

    @Override
    public void add(Mem0EpisodicStore.Mem0Client.AddRequest request) {
        String body = jsonCodec.encode(request.toPayload());
        HttpResponse<String> response = send("POST", "/memories", body);
        requireSuccess(response, "写入情景记忆");
    }

    @Override
    public List<Mem0EpisodicStore.Mem0Client.MemoryEntry> search(
            String query, int topK, String tenantId, String ownerKey) {
        Map<String, Object> payload = Map.of(
                "query", query,
                "limit", topK,
                "filters", Map.of("tenant_id", tenantId, "owner_key", ownerKey));
        HttpResponse<String> response = send("POST", "/memories/search", jsonCodec.encode(payload));
        requireSuccess(response, "检索情景记忆");
        return parseEntries(response.body());
    }

    @Override
    public List<Mem0EpisodicStore.Mem0Client.MemoryEntry> list(String tenantId, String ownerKey) {
        Map<String, Object> payload = Map.of(
                "filters", Map.of("tenant_id", tenantId, "owner_key", ownerKey));
        HttpResponse<String> response = send("POST", "/memories/list", jsonCodec.encode(payload));
        requireSuccess(response, "列出席景记忆");
        return parseEntries(response.body());
    }

    @Override
    public List<Mem0EpisodicStore.Mem0Client.MemoryEntry> list(
            String tenantId, String ownerKey, int topK) {
        // 条数上限下推到服务端 —— mem0 的列表接口支持 limit。
        Map<String, Object> payload = Map.of(
                "limit", topK,
                "filters", Map.of("tenant_id", tenantId, "owner_key", ownerKey));
        HttpResponse<String> response = send("POST", "/memories/list", jsonCodec.encode(payload));
        requireSuccess(response, "列出席景记忆");
        return parseEntries(response.body());
    }

    @Override
    public boolean archive(String id, String tenantId, String ownerKey) {
        Map<String, Object> payload = Map.of(
                "id", id,
                "archived", true,
                "filters", Map.of("tenant_id", tenantId, "owner_key", ownerKey));
        HttpResponse<String> response = send("PATCH", "/memories/" + id, jsonCodec.encode(payload));
        requireSuccess(response, "归档情景记忆");
        return true;
    }

    /**
     * 发起一次 HTTP 请求。
     *
     * @param method HTTP 方法
     * @param path   相对路径
     * @param body   请求体
     * @return 响应
     */
    private HttpResponse<String> send(String method, String path, String body) {
        URI uri = baseUri.resolve(path);
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri)
                .timeout(requestTimeout)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                // 认证头：mem0 的服务接口使用 Bearer 认证。
                .header("Authorization", "Bearer " + apiKey);
        HttpRequest.BodyPublisher publisher = body == null
                ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8);
        builder.method(method, publisher);
        try {
            return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException exception) {
            throw new Mem0EpisodicStore.Mem0ClientException(
                    "调用 mem0 失败（网络传输错误）: " + method + " " + uri, exception);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new Mem0EpisodicStore.Mem0ClientException(
                    "调用 mem0 被中断: " + method + " " + uri, exception);
        }
    }

    /**
     * 校验响应状态并映射错误。
     *
     * @param response 响应
     * @param action   动作描述，用于错误消息
     */
    private static void requireSuccess(HttpResponse<String> response, String action) {
        int status = response.statusCode();
        if (status >= 200 && status < 300) {
            return;
        }
        String detail = response.body() == null ? "" : response.body();
        if (status == 401 || status == 403) {
            throw new Mem0EpisodicStore.Mem0ClientException(
                    action + "失败：认证或授权被拒绝（HTTP " + status + "）: " + detail, null);
        }
        if (status >= 400 && status < 500) {
            throw new Mem0EpisodicStore.Mem0ClientException(
                    action + "失败：请求非法（HTTP " + status + "）: " + detail, null);
        }
        throw new Mem0EpisodicStore.Mem0ClientException(
                action + "失败：mem0 服务端故障（HTTP " + status + "）: " + detail, null);
    }

    /**
     * 解析响应中的情景条目。
     *
     * @param body 响应体
     * @return 条目列表
     */
    private List<Mem0EpisodicStore.Mem0Client.MemoryEntry> parseEntries(String body) {
        List<Map<String, Object>> raw = jsonCodec.decodeEntries(body);
        List<Mem0EpisodicStore.Mem0Client.MemoryEntry> entries = new ArrayList<>();
        for (Map<String, Object> item : raw) {
            Map<String, Object> metadata = metadataOf(item);
            entries.add(new Mem0EpisodicStore.Mem0Client.MemoryEntry(
                    stringOf(item.get("id")),
                    stringOf(metadata.get("tenant_id")),
                    stringOf(metadata.get("owner_key")),
                    stringOf(item.get("memory")),
                    doubleOf(metadata.get("weight"), 1.0d),
                    instantOf(metadata.get("created_at")),
                    Boolean.TRUE.equals(metadata.get("archived"))));
        }
        return List.copyOf(entries);
    }

    /**
     * 取出条目上的元数据。
     *
     * @param item 条目
     * @return 元数据；缺失时返回空映射
     */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> metadataOf(Map<String, Object> item) {
        Object metadata = item.get("metadata");
        if (metadata instanceof Map<?, ?> map) {
            return (Map<String, Object>) map;
        }
        return Map.of();
    }

    /**
     * 把取值转为字符串。
     *
     * @param value 取值
     * @return 字符串；为 {@code null} 时返回空串
     */
    private static String stringOf(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    /**
     * 把取值转为双精度数。
     *
     * @param value        取值
     * @param defaultValue 缺省值
     * @return 数值
     */
    private static double doubleOf(Object value, double defaultValue) {
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        if (value instanceof String text) {
            try {
                return Double.parseDouble(text.trim());
            } catch (NumberFormatException exception) {
                return defaultValue;
            }
        }
        return defaultValue;
    }

    /**
     * 把取值转为时间戳。
     *
     * @param value 取值
     * @return 时间戳；无法解析时返回纪元时刻
     */
    private static Instant instantOf(Object value) {
        if (value instanceof Number number) {
            return Instant.ofEpochMilli(number.longValue());
        }
        if (value instanceof String text) {
            try {
                return Instant.parse(text.trim());
            } catch (RuntimeException exception) {
                return Instant.EPOCH;
            }
        }
        return Instant.EPOCH;
    }

    /**
     * JSON 编解码器 —— 把 JSON 细节收敛在 adapter 内部。
     *
     * <p>用接口而非直接依赖某个 JSON 库，是为了让 adapter 的公开 API
     * 不出现第三方类型。
     */
    public interface JsonCodec {

        /**
         * 编码为 JSON 文本。
         *
         * @param payload 待编码的对象
         * @return JSON 文本
         */
        String encode(Map<String, Object> payload);

        /**
         * 解码情景条目列表。
         *
         * @param json JSON 文本
         * @return 条目列表
         */
        List<Map<String, Object>> decodeEntries(String json);
    }
}
