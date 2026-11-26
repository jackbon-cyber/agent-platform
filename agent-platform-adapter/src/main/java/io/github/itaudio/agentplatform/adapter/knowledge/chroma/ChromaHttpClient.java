package io.github.itaudio.agentplatform.adapter.knowledge.chroma;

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
 * Chroma HTTP 客户端 —— Chroma 向量库的 HTTP 协议适配。
 *
 * <p><b>为什么走 HTTP 而不是 Chroma 的 Python/Java 客户端</b>：
 * Chroma 官方客户端面向 Python 生态，Java 侧无对等的一等公民实现；
 * 而 Chroma 服务端本身提供稳定的 v2 HTTP API。
 * 走 HTTP 意味着：① adapter 不引入任何厂商制品（依赖面干净）；
 * ② 换 Chroma 版本只需改报文格式，端口契约与调用方不变。
 *
 * <p><b>协议形态</b>（Chroma v2 API）：
 * <ul>
 *   <li>建/取集合：{@code POST /api/v2/tenants/{tenant}/databases/{db}/collections}
 *       请求体 {@code {"name": "...", "get_or_create": true}}，
 *       响应体含集合 {@code id}；</li>
 *   <li>写入：{@code POST /api/v2/tenants/{tenant}/databases/{db}/collections/{id}/add}
 *       请求体含 {@code ids / embeddings / documents / metadatas}；</li>
 *   <li>查询：{@code POST .../collections/{id}/query}
 *       请求体含 {@code query_embeddings / n_results / where / include}；</li>
 *   <li>删除：{@code POST .../collections/{id}/delete}。</li>
 * </ul>
 *
 * <p><b>知识库隔离靠「一库一集合」承载</b>：
 * Chroma 的集合没有「多租户过滤」概念，
 * 因此本客户端把 {@code knowledgeId} 映射为<b>独立集合</b> ——
 * 隔离由服务端集合边界保证，而不是靠 WHERE 条件（漏写即串库）。
 *
 * <p><b>错误映射</b>：网络错误 / 4xx / 5xx 统一映射为
 * {@link ChromaClientException} —— 该异常只携带字符串信息，零技术栈类型。
 */
public final class ChromaHttpClient {

    /** 默认租户名。 */
    public static final String DEFAULT_TENANT = "default_tenant";

    /** 默认数据库名。 */
    public static final String DEFAULT_DATABASE = "default_database";

    /** 默认请求超时。 */
    public static final Duration DEFAULT_REQUEST_TIMEOUT = Duration.ofSeconds(30);

    /** 服务基址，例如 {@code http://chroma.internal:8000}。 */
    private final URI baseUri;

    /** 租户名。 */
    private final String tenant;

    /** 数据库名。 */
    private final String database;

    /** API Key；为空表示不需要凭据。 */
    private final String apiKey;

    /** HTTP 客户端。 */
    private final HttpClient httpClient;

    /** 请求超时。 */
    private final Duration requestTimeout;

    /** JSON 编解码器。 */
    private final ChromaJsonCodec jsonCodec;

    /**
     * 创建 Chroma HTTP 客户端。
     *
     * @param baseUri 服务基址；不可为 {@code null}
     * @param apiKey  API Key；为空表示不需要凭据
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public ChromaHttpClient(URI baseUri, String apiKey) {
        this(baseUri, apiKey, DEFAULT_TENANT, DEFAULT_DATABASE, DEFAULT_REQUEST_TIMEOUT);
    }

    /**
     * 创建 Chroma HTTP 客户端。
     *
     * @param baseUri        服务基址；不可为 {@code null}
     * @param apiKey         API Key；为空表示不需要凭据
     * @param tenant         租户名；不可为空白
     * @param database       数据库名；不可为空白
     * @param requestTimeout 请求超时；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public ChromaHttpClient(
            URI baseUri,
            String apiKey,
            String tenant,
            String database,
            Duration requestTimeout) {
        this(baseUri, apiKey, tenant, database, requestTimeout, new ChromaJsonCodec());
    }

    /**
     * 创建 Chroma HTTP 客户端 —— 显式指定编解码器。
     *
     * @param baseUri        服务基址；不可为 {@code null}
     * @param apiKey         API Key；为空表示不需要凭据
     * @param tenant         租户名；不可为空白
     * @param database       数据库名；不可为空白
     * @param requestTimeout 请求超时；不可为 {@code null}
     * @param jsonCodec      JSON 编解码器；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public ChromaHttpClient(
            URI baseUri,
            String apiKey,
            String tenant,
            String database,
            Duration requestTimeout,
            ChromaJsonCodec jsonCodec) {
        if (baseUri == null) {
            throw new IllegalArgumentException("Chroma 服务基址不能为空");
        }
        if (tenant == null || tenant.isBlank()) {
            throw new IllegalArgumentException("Chroma 租户名不能为空");
        }
        if (database == null || database.isBlank()) {
            throw new IllegalArgumentException("Chroma 数据库名不能为空");
        }
        if (requestTimeout == null) {
            throw new IllegalArgumentException("请求超时不能为空");
        }
        if (jsonCodec == null) {
            throw new IllegalArgumentException("JSON 编解码器不能为空");
        }
        this.baseUri = baseUri;
        this.apiKey = apiKey;
        this.tenant = tenant.trim();
        this.database = database.trim();
        this.requestTimeout = requestTimeout;
        this.jsonCodec = jsonCodec;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();
    }

    /**
     * 取出（或创建）指定知识库对应的集合。
     *
     * @param knowledgeId 知识库标识；不可为空白
     * @return 集合标识
     * @throws ChromaClientException 调用失败时抛出
     */
    public String collectionOf(String knowledgeId) {
        if (knowledgeId == null || knowledgeId.isBlank()) {
            throw new IllegalArgumentException("知识库标识不能为空");
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("name", knowledgeId);
        // get_or_create 让「首次建集合」与「取已有集合」走同一条路径 ——
        // 少一条分支就少一处「集合不存在」的失败模式。
        payload.put("get_or_create", Boolean.TRUE);
        HttpResponse<String> response = send("POST", collectionsPath(), jsonCodec.encode(payload));
        Map<String, Object> body = jsonCodec.decodeObject(response.body());
        Object id = body.get("id");
        if (id == null || String.valueOf(id).isBlank()) {
            throw new ChromaClientException(
                    "Chroma 创建集合 " + knowledgeId + " 的响应缺少集合标识: " + response.body(), null);
        }
        return String.valueOf(id);
    }

    /**
     * 向集合写入一批文档。
     *
     * @param collectionId 集合标识；不可为空白
     * @param sourceIds    来源标识列表；不可为空
     * @param embeddings  嵌入向量列表；不可为空
     * @param documents   文档文本列表；不可为空
     * @param metadatas   元数据列表；不可为空
     * @throws ChromaClientException 调用失败时抛出
     */
    public void add(
            String collectionId,
            List<String> sourceIds,
            List<float[]> embeddings,
            List<String> documents,
            List<Map<String, Object>> metadatas) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("ids", sourceIds);
        payload.put("embeddings", toEmbeddingPayload(embeddings));
        payload.put("documents", documents);
        payload.put("metadatas", metadatas);
        HttpResponse<String> response = send(
                "POST", collectionPath(collectionId) + "/add", jsonCodec.encode(payload));
        requireSuccess(response, "向 Chroma 集合 " + collectionId + " 写入文档");
    }

    /**
     * 按向量查询集合。
     *
     * @param collectionId 集合标识；不可为空白
     * @param embedding    查询向量；不可为 {@code null}
     * @param topK         返回条数上限；必须为正整数
     * @param where        结构化过滤条件；为空表示不过滤
     * @return 命中列表（按相关度降序）
     * @throws ChromaClientException 调用失败时抛出
     */
    public List<ChromaHit> query(
            String collectionId, float[] embedding, int topK, Map<String, Object> where) {
        if (topK <= 0) {
            throw new IllegalArgumentException("返回条数上限必须为正整数，实际取值: " + topK);
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("query_embeddings", toEmbeddingPayload(List.of(embedding)));
        payload.put("n_results", topK);
        payload.put("include", List.of("documents", "metadatas", "distances"));
        if (where != null && !where.isEmpty()) {
            payload.put("where", where);
        }
        HttpResponse<String> response = send(
                "POST", collectionPath(collectionId) + "/query", jsonCodec.encode(payload));
        requireSuccess(response, "查询 Chroma 集合 " + collectionId);
        return jsonCodec.decodeHits(response.body());
    }

    /**
     * 从集合中删除若干来源标识。
     *
     * @param collectionId 集合标识；不可为空白
     * @param sourceIds    来源标识列表；不可为空
     * @throws ChromaClientException 调用失败时抛出
     */
    public void delete(String collectionId, List<String> sourceIds) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("ids", sourceIds);
        HttpResponse<String> response = send(
                "POST", collectionPath(collectionId) + "/delete", jsonCodec.encode(payload));
        requireSuccess(response, "从 Chroma 集合 " + collectionId + " 删除文档");
    }

    /**
     * 集合路径 —— 租户与数据库在路径里，集合标识在末段。
     *
     * @return 集合路径
     */
    private String collectionsPath() {
        return "/api/v2/tenants/" + tenant + "/databases/" + database + "/collections";
    }

    /**
     * 单个集合的路径。
     *
     * @param collectionId 集合标识
     * @return 集合路径
     */
    private String collectionPath(String collectionId) {
        return collectionsPath() + "/" + collectionId;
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
                .header("Accept", "application/json");
        if (apiKey != null && !apiKey.isBlank()) {
            builder.header("Authorization", "Bearer " + apiKey);
        }
        if (body != null) {
            builder.header("Content-Type", "application/json");
            builder.method(method, HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        } else {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        }
        try {
            return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException exception) {
            throw new ChromaClientException(
                    "调用 Chroma 服务失败（网络传输错误）: " + method + " " + uri, exception);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new ChromaClientException(
                    "调用 Chroma 服务被中断: " + method + " " + uri, exception);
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
            throw new ChromaClientException(
                    action + "失败：认证或授权被拒绝（HTTP " + status + "）: " + detail, null);
        }
        if (status >= 400 && status < 500) {
            throw new ChromaClientException(
                    action + "失败：请求非法（HTTP " + status + "）: " + detail, null);
        }
        throw new ChromaClientException(
                action + "失败：Chroma 服务端故障（HTTP " + status + "）: " + detail, null);
    }

    /**
     * 把向量列表转成 JSON 可承载的二维数组。
     *
     * <p><b>为什么用 {@code List<List<Double>>} 而不是 {@code float[][]}</b>：
     * Jackson 能直接序列化 {@code float[]}，
     * 但转成盒装的 {@code List<List<Double>>} 后编码器只需处理
     * {@code Map}/{@code List}/{@code Number}/{@code String} 四种类型，
     * 与 {@link ChromaJsonCodec} 的类型约定保持一致。
     *
     * @param embeddings 向量列表
     * @return 二维数组形态
     */
    private static List<List<Double>> toEmbeddingPayload(List<float[]> embeddings) {
        List<List<Double>> payload = new ArrayList<>(embeddings.size());
        for (float[] embedding : embeddings) {
            List<Double> components = new ArrayList<>(embedding.length);
            for (float component : embedding) {
                components.add((double) component);
            }
            payload.add(components);
        }
        return payload;
    }

    /**
     * Chroma 的失败异常 —— 只携带字符串信息，零技术栈类型。
     *
     * <p><b>为什么单独成类而不是内嵌在客户端里</b>：
     * 编解码器也要用它抛错，
     * 内嵌类会让编解码器反向依赖客户端 ——
     * 两个平级组件之间出现依赖方向不对称的耦合。
     */
    public static final class ChromaClientException extends RuntimeException {

        /**
         * 以消息与原因构造。
         *
         * @param message 错误消息；须可定位
         * @param cause   原因；可为 {@code null}
         */
        public ChromaClientException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
