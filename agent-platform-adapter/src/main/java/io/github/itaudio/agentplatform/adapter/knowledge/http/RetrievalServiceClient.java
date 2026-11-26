package io.github.itaudio.agentplatform.adapter.knowledge.http;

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

/**
 * 检索服务的 HTTP 客户端 —— 真实的请求/响应模型、认证头与错误映射。
 *
 * <p><b>为什么用 JDK 内置的 {@link HttpClient}</b>（环境约束）：
 * 内网 Maven 拉不到庞大的检索服务 SDK，
 * 而 JDK 自带的 HTTP 客户端已足够承载「JSON over HTTP」的检索协议。
 * 同时它保证 adapter 的公开 API 上不出现第三方 HTTP 类型。
 *
 * <p><b>错误映射</b>：
 * <ul>
 *   <li>HTTP 2xx → 正常返回；</li>
 *   <li>HTTP 401 / 403 → 认证/授权失败；</li>
 *   <li>HTTP 4xx → 请求非法；</li>
 *   <li>HTTP 5xx → 服务端故障；</li>
 *   <li>网络中断 / 超时 → 传输失败。</li>
 * </ul>
 * 全部映射为 {@link RetrievalServiceClient.RetrievalClientException} ——
 * 该异常类型不含任何技术栈类型。
 *
 * <p><b>零第三方依赖</b>：本类只用 JDK 类型。
 */
public final class RetrievalServiceClient implements KnowledgeServiceClient {

    /** 服务基址，例如 {@code http://retrieval.internal:9200}。 */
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
     * 创建检索服务 HTTP 客户端。
     *
     * @param baseUri       服务基址；不可为 {@code null}
     * @param apiKey        API Key；不可为空白
     * @param jsonCodec     JSON 编解码器；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public RetrievalServiceClient(URI baseUri, String apiKey, JsonCodec jsonCodec) {
        this(baseUri, apiKey, jsonCodec, HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build(), Duration.ofSeconds(30));
    }

    /**
     * 创建检索服务 HTTP 客户端。
     *
     * @param baseUri        服务基址；不可为 {@code null}
     * @param apiKey         API Key；不可为空白
     * @param jsonCodec      JSON 编解码器；不可为 {@code null}
     * @param httpClient     HTTP 客户端；不可为 {@code null}
     * @param requestTimeout 请求超时；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public RetrievalServiceClient(
            URI baseUri,
            String apiKey,
            JsonCodec jsonCodec,
            HttpClient httpClient,
            Duration requestTimeout) {
        if (baseUri == null) {
            throw new IllegalArgumentException("检索服务基址不能为空");
        }
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalArgumentException("检索服务 API Key 不能为空");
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
    public void index(String knowledgeId, Map<String, Object> document) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("knowledge_id", knowledgeId);
        payload.putAll(document);
        HttpResponse<String> response = send("POST", "/knowledge/" + knowledgeId + "/documents", jsonCodec.encode(payload));
        requireSuccess(response, "写入知识库 " + knowledgeId);
    }

    @Override
    public List<Map<String, Object>> search(String knowledgeId, String query, int topK) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("knowledge_id", knowledgeId);
        payload.put("query", query);
        // 条数上限下推到服务端 —— 契约参数必须真生效。
        payload.put("limit", topK);
        HttpResponse<String> response = send("POST", "/knowledge/" + knowledgeId + "/search", jsonCodec.encode(payload));
        requireSuccess(response, "检索知识库 " + knowledgeId);
        return jsonCodec.decodeDocuments(response.body());
    }

    @Override
    public List<String> listSourceIds(String knowledgeId) {
        HttpResponse<String> response = send("GET", "/knowledge/" + knowledgeId + "/documents", null);
        requireSuccess(response, "列举知识库 " + knowledgeId + " 的来源标识");
        List<String> sourceIds = new ArrayList<>();
        for (Map<String, Object> item : jsonCodec.decodeDocuments(response.body())) {
            Object sourceId = item.get("source_id");
            if (sourceId != null && !String.valueOf(sourceId).isBlank()) {
                sourceIds.add(String.valueOf(sourceId));
            }
        }
        return sourceIds;
    }

    /**
     * 发起一次 HTTP 请求。
     *
     * @param method HTTP 方法
     * @param path   相对路径
     * @param body   请求体；{@code null} 表示无请求体
     * @return 响应
     */
    private HttpResponse<String> send(String method, String path, String body) {
        URI uri = baseUri.resolve(path);
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri)
                .timeout(requestTimeout)
                .header("Accept", "application/json")
                // 认证头：检索服务接口使用 Bearer 认证。
                .header("Authorization", "Bearer " + apiKey);
        if (body != null) {
            builder.header("Content-Type", "application/json");
            builder.method(method, HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        } else {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        }
        try {
            return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException exception) {
            throw new RetrievalClientException(
                    "调用检索服务失败（网络传输错误）: " + method + " " + uri, exception);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new RetrievalClientException(
                    "调用检索服务被中断: " + method + " " + uri, exception);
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
            throw new RetrievalClientException(
                    action + "失败：认证或授权被拒绝（HTTP " + status + "）: " + detail, null);
        }
        if (status >= 400 && status < 500) {
            throw new RetrievalClientException(
                    action + "失败：请求非法（HTTP " + status + "）: " + detail, null);
        }
        throw new RetrievalClientException(
                action + "失败：检索服务端故障（HTTP " + status + "）: " + detail, null);
    }
}
