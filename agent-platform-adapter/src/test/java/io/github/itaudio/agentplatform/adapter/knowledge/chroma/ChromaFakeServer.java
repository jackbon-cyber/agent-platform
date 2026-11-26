package io.github.itaudio.agentplatform.adapter.knowledge.chroma;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Chroma 假服务端 —— 契约测试用的<b>协议级</b>桩服务。
 *
 * <p><b>为什么需要它</b>：
 * 契约断言的对象是「适配器把 Chroma 协议翻译成检索命中」这段逻辑。
 * 本机没有 Chroma 服务，而 mock 掉 HTTP 客户端等于把
 * 「协议是否说得通」这一段验证删掉了 —— 而协议恰恰是最容易出错的地方。
 * 因此这里起一个<b>真实</b>的 HTTP 服务端，复刻 Chroma v2 的报文形态。
 *
 * <p><b>假服务端带真实语义</b>：
 * 服务端真的<b>按集合隔离数据</b> ——
 * 不同知识库映射到不同集合，查询只在该集合内检索。
 * 否则测到的就不是「隔离是否生效」，而是另一条（更弱的）实现路径。
 *
 * <p><b>协议形态必须复刻真实 Chroma</b>：
 * Chroma v2 的查询响应是<b>嵌套数组</b>（外层是查询条数，内层是列内容）。
 * 桩服务若返回扁平数组，测到的只是「适配器适配了一个虚构格式」。
 */
public final class ChromaFakeServer implements AutoCloseable {

    /** 集合名 → 集合标识。 */
    private final Map<String, String> collectionIdsByName = new ConcurrentHashMap<>();

    /** 集合标识 → 该集合内的文档（来源标识 → 文本）。 */
    private final Map<String, Map<String, String>> documentsByCollection = new ConcurrentHashMap<>();

    /** HTTP 服务端。 */
    private final HttpServer server;

    /**
     * 启动桩服务。
     *
     * @throws IOException 端口绑定失败时抛出
     */
    public ChromaFakeServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v2/", this::handle);
        server.start();
    }

    /**
     * 服务端基址。
     *
     * @return 基址（不含尾斜杠）
     */
    public String baseUri() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @Override
    public void close() {
        server.stop(0);
    }

    /**
     * 分发请求 —— 按路径与方法区分 Chroma 的四类操作。
     *
     * @param exchange 交换对象
     * @throws IOException 写出响应失败时抛出
     */
    private void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String method = exchange.getRequestMethod();
        String requestBody = new String(
                exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);

        String response;
        if (path.endsWith("/collections") && "POST".equals(method)) {
            response = createCollection(requestBody);
        } else if (path.endsWith("/add") && "POST".equals(method)) {
            response = addDocuments(path, requestBody);
        } else if (path.endsWith("/query") && "POST".equals(method)) {
            response = queryCollection(path, requestBody);
        } else if (path.endsWith("/delete") && "POST".equals(method)) {
            response = deleteDocuments(path, requestBody);
        } else {
            response = "{}";
        }
        byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, bytes.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(bytes);
        }
    }

    /**
     * 处理建集合请求 —— 返回稳定的集合标识。
     *
     * @param requestBody 请求体
     * @return 响应体
     */
    private String createCollection(String requestBody) {
        String name = extractStringField(requestBody, "name");
        // 同一集合名必须始终映射到同一集合标识 ——
        // 否则「取已有集合」会拿到新标识，写入与查询落在不同集合上。
        String collectionId = collectionIdsByName.computeIfAbsent(
                name, ignored -> "collection-" + Integer.toHexString(name.hashCode()));
        return "{\"id\":\"" + collectionId + "\",\"name\":\"" + name + "\"}";
    }

    /**
     * 处理写入请求 —— 把文档记到该集合里。
     *
     * @param path        请求路径
     * @param requestBody 请求体
     * @return 响应体
     */
    private String addDocuments(String path, String requestBody) {
        String collectionId = collectionIdOfPath(path);
        Map<String, String> documents = documentsByCollection.computeIfAbsent(
                collectionId, ignored -> new ConcurrentHashMap<>());
        List<String> ids = extractStringArrayField(requestBody, "ids");
        List<String> contents = extractStringArrayField(requestBody, "documents");
        for (int index = 0; index < Math.min(ids.size(), contents.size()); index++) {
            documents.put(ids.get(index), contents.get(index));
        }
        return "{\"ids\":" + quoteAll(ids) + "}";
    }

    /**
     * 处理查询请求 —— 只在该集合内检索，并按距离升序返回。
     *
     * @param path        请求路径
     * @param requestBody 请求体
     * @return 响应体
     */
    private String queryCollection(String path, String requestBody) {
        String collectionId = collectionIdOfPath(path);
        Map<String, String> documents = documentsByCollection.getOrDefault(
                collectionId, Map.of());
        int nResults = extractIntField(requestBody, "n_results");

        List<String> ids = new ArrayList<>();
        List<String> contents = new ArrayList<>();
        List<Double> distances = new ArrayList<>();
        // 距离按「来源标识长度」给出一个确定性排序 ——
        // 契约断言「按分数降序」需要服务端真的按距离升序返回。
        documents.entrySet().stream()
                .sorted((left, right) -> Integer.compare(
                        left.getKey().length(), right.getKey().length()))
                .limit(Math.max(nResults, 0))
                .forEach(entry -> {
                    ids.add(entry.getKey());
                    contents.add(entry.getValue());
                    distances.add((double) entry.getKey().length() / 100.0d);
                });

        // Chroma v2 的查询响应是<b>嵌套数组</b>形态：
        // 外层是「查询条数」，内层是「该条的列内容」。
        // 本端口只发起单条向量查询，因此外层恒为单元素数组。
        return "{\"ids\":[[" + quoteAll(ids) + "]]"
                + ",\"documents\":[[" + quoteAll(contents) + "]]"
                + ",\"distances\":[[" + joinDoubles(distances) + "]]}";
    }

    /**
     * 处理删除请求。
     *
     * @param path        请求路径
     * @param requestBody 请求体
     * @return 响应体
     */
    private String deleteDocuments(String path, String requestBody) {
        String collectionId = collectionIdOfPath(path);
        Map<String, String> documents = documentsByCollection.getOrDefault(
                collectionId, Map.of());
        for (String sourceId : extractStringArrayField(requestBody, "ids")) {
            documents.remove(sourceId);
        }
        return "{}";
    }

    /**
     * 从路径末段取集合标识。
     *
     * <p>路径形态为 {@code /api/v2/tenants/{t}/databases/{d}/collections/{id}/{operation}}，
     * 末段是操作名（{@code add} / {@code query} / {@code delete}），
     * 倒数第二段才是集合标识。
     *
     * @param path 请求路径
     * @return 集合标识
     */
    private static String collectionIdOfPath(String path) {
        int lastSlash = path.lastIndexOf('/');
        if (lastSlash < 0) {
            return path;
        }
        int previousSlash = path.lastIndexOf('/', lastSlash - 1);
        if (previousSlash < 0) {
            return path.substring(0, lastSlash);
        }
        return path.substring(previousSlash + 1, lastSlash);
    }

    /**
     * 从 JSON 文本里取一个字符串字段 —— 轻量扫描，够用即可。
     *
     * @param json JSON 文本
     * @param key  字段名
     * @return 字段值；未找到时返回空串
     */
    private static String extractStringField(String json, String key) {
        String marker = "\"" + key + "\"";
        int keyIndex = json.indexOf(marker);
        if (keyIndex < 0) {
            return "";
        }
        int colonIndex = json.indexOf(':', keyIndex + marker.length());
        if (colonIndex < 0) {
            return "";
        }
        int quoteStart = json.indexOf('"', colonIndex);
        if (quoteStart < 0) {
            return "";
        }
        int quoteEnd = json.indexOf('"', quoteStart + 1);
        return quoteEnd < 0 ? "" : json.substring(quoteStart + 1, quoteEnd);
    }

    /**
     * 从 JSON 文本里取一个整数字段。
     *
     * @param json JSON 文本
     * @param key  字段名
     * @return 字段值；未找到时返回 {@code 0}
     */
    private static int extractIntField(String json, String key) {
        String marker = "\"" + key + "\"";
        int keyIndex = json.indexOf(marker);
        if (keyIndex < 0) {
            return 0;
        }
        int colonIndex = json.indexOf(':', keyIndex + marker.length());
        if (colonIndex < 0) {
            return 0;
        }
        int valueStart = colonIndex + 1;
        while (valueStart < json.length()
                && !Character.isDigit(json.charAt(valueStart))
                && json.charAt(valueStart) != '-') {
            valueStart++;
        }
        int valueEnd = valueStart;
        while (valueEnd < json.length()
                && (Character.isDigit(json.charAt(valueEnd)) || json.charAt(valueEnd) == '.')) {
            valueEnd++;
        }
        try {
            return Integer.parseInt(json.substring(valueStart, valueEnd).replace(".0", ""));
        } catch (NumberFormatException exception) {
            return 0;
        }
    }

    /**
     * 从 JSON 文本里取一个字符串数组字段。
     *
     * @param json JSON 文本
     * @param key  字段名
     * @return 数组元素；未找到时返回空列表
     */
    private static List<String> extractStringArrayField(String json, String key) {
        String marker = "\"" + key + "\"";
        int keyIndex = json.indexOf(marker);
        if (keyIndex < 0) {
            return List.of();
        }
        int arrayStart = json.indexOf('[', keyIndex);
        if (arrayStart < 0) {
            return List.of();
        }
        int arrayEnd = json.indexOf(']', arrayStart);
        if (arrayEnd < 0) {
            return List.of();
        }
        String inner = json.substring(arrayStart + 1, arrayEnd);
        List<String> values = new ArrayList<>();
        int cursor = 0;
        while (cursor < inner.length()) {
            int quoteStart = inner.indexOf('"', cursor);
            if (quoteStart < 0) {
                break;
            }
            int quoteEnd = inner.indexOf('"', quoteStart + 1);
            if (quoteEnd < 0) {
                break;
            }
            values.add(inner.substring(quoteStart + 1, quoteEnd));
            cursor = quoteEnd + 1;
        }
        return values;
    }

    /**
     * 把字符串列表渲染为 JSON 数组片段。
     *
     * @param values 字符串列表
     * @return JSON 数组片段（不含外层方括号）
     */
    private static String quoteAll(List<String> values) {
        List<String> quoted = new ArrayList<>(values.size());
        for (String value : values) {
            quoted.add("\"" + value.replace("\"", "\\\"") + "\"");
        }
        return String.join(",", quoted);
    }

    /**
     * 把数值列表渲染为 JSON 数组片段。
     *
     * @param values 数值列表
     * @return JSON 数组片段（不含外层方括号）
     */
    private static String joinDoubles(List<Double> values) {
        List<String> rendered = new ArrayList<>(values.size());
        for (Double value : values) {
            rendered.add(String.valueOf(value));
        }
        return String.join(",", rendered);
    }

    /**
     * 构造一个直接写入集合的适配器 —— 供契约测试造「已知数据」用。
     *
     * @param baseUri 服务端基址
     * @param dimensions 向量维度
     * @return 适配器
     */
    public static ChromaRetrieverAdapter adapterFor(String baseUri, int dimensions) {
        return new ChromaRetrieverAdapter(
                new ChromaHttpClient(java.net.URI.create(baseUri), "contract-key"),
                new io.github.itaudio.agentplatform.spi.memory.LexicalBagEmbeddingStrategy(dimensions));
    }

    /**
     * 构造一批待写入的文档。
     *
     * @param sourceId 来源标识
     * @param content  文档内容
     * @return 文档
     */
    static Map<String, Object> document(String sourceId, String content) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("sourceId", sourceId);
        return metadata;
    }
}
