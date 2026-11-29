package io.github.itaudio.agentplatform.adapter.loop.git;

import io.github.itaudio.agentplatform.spi.loop.GitPlatformPort;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Git 平台适配器的共享支撑 —— 两个实现的 HTTP 调用与错误映射。
 *
 * <p><b>为什么把共用部分抽出来</b>：
 * Gitea 与 GitLab 的差异在于<b>端点路径</b>与<b>响应字段名</b>，
 * 而不在于「怎么发一个带鉴权的 POST、怎么读 JSON、怎么把失败映射成异常」。
 * 共用部分抽出来后，差异只体现在端点与字段映射上 ——
 * 两个实现的差异一眼可见，也不会各自漂移出不同的错误语义。
 *
 * <p><b>为什么不复用平台既有的 HTTP 客户端</b>：
 * 平台既有的是「按业务语义封装」的客户端（如 {@code HttpModelProvider}、
 * {@code HttpMcpClient}），各自带协议形状的编解码。
 * Git 平台适配器要处理的是「同一族 API 的两种方言」，
 * 用通用的请求/响应原语更直接 —— 也避免为了复用而把两种方言硬塞进一个既有契约。
 *
 * <p><b>只用 JDK 的 {@link HttpClient}</b>：不引入额外 HTTP 依赖，
 * 也让本类不绑定任何客户端技术栈。
 */
final class GitPlatformAdapterSupport {

    /**
     * HTTP 客户端。
     */
    private final HttpClient httpClient;

    /**
     * 平台根地址。
     */
    private final String baseUrl;

    /**
     * 访问令牌。
     */
    private final String token;

    /**
     * 请求超时。
     */
    private final Duration requestTimeout;

    /**
     * 构造支撑对象。
     *
     * @param httpClient     HTTP 客户端；不可为 {@code null}
     * @param baseUrl        平台根地址；不可为空白
     * @param token          访问令牌；不可为空白
     * @param requestTimeout 请求超时；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     */
    GitPlatformAdapterSupport(HttpClient httpClient, String baseUrl, String token,
                              Duration requestTimeout) {
        if (httpClient == null) {
            throw new IllegalArgumentException("HTTP 客户端不能为空");
        }
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new IllegalArgumentException("平台根地址不能为空");
        }
        if (token == null || token.isBlank()) {
            throw new IllegalArgumentException("访问令牌不能为空");
        }
        if (requestTimeout == null) {
            throw new IllegalArgumentException("请求超时不能为空");
        }
        this.httpClient = httpClient;
        this.baseUrl = baseUrl.trim().replaceAll("/+$", "");
        this.token = token.trim();
        this.requestTimeout = requestTimeout;
    }

    /**
     * 返回平台根地址。
     *
     * @return 平台根地址；不含尾部斜杠
     */
    String baseUrl() {
        return baseUrl;
    }

    /**
     * 发起一次 POST 请求。
     *
     * @param path    端点路径；不可为空白
     * @param payload 请求体 JSON；不可为 {@code null}
     * @return 响应体文本
     * @throws GitPlatformPort.GitPlatformException 请求失败时抛出（错误须可定位）
     */
    String post(String path, String payload) {
        return send("POST", path, payload);
    }

    /**
     * 发起一次 GET 请求。
     *
     * @param path 端点路径；不可为空白
     * @return 响应体文本
     * @throws GitPlatformPort.GitPlatformException 请求失败时抛出（错误须可定位）
     */
    String get(String path) {
        return send("GET", path, null);
    }

    /**
     * 执行一次 HTTP 请求。
     *
     * @param method  HTTP 方法
     * @param path    端点路径
     * @param payload 请求体；可为 {@code null}
     * @return 响应体文本
     * @throws GitPlatformPort.GitPlatformException 请求失败时抛出
     */
    private String send(String method, String path, String payload) {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + path))
                .timeout(requestTimeout)
                .header("Authorization", "token " + token)
                .header("Content-Type", "application/json");
        if (payload == null) {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        } else {
            builder.method(method, HttpRequest.BodyPublishers.ofString(payload));
        }
        try {
            HttpResponse<String> response = httpClient.send(
                    builder.build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() >= 300) {
                throw new GitPlatformPort.GitPlatformException(
                        "Git 平台 " + method + " " + path + " 失败，状态码 "
                                + response.statusCode() + "，响应: " + response.body());
            }
            return response.body();
        } catch (IOException exception) {
            throw new GitPlatformPort.GitPlatformException(
                    "Git 平台 " + method + " " + path + " 请求异常: " + exception.getMessage(), exception);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new GitPlatformPort.GitPlatformException(
                    "Git 平台 " + method + " " + path + " 请求被中断", exception);
        }
    }

    /**
     * 把字段集合编码为 JSON 文本。
     *
     * @param fields 字段集合；不可为 {@code null}
     * @return JSON 文本
     */
    static String toJson(Map<String, String> fields) {
        StringBuilder builder = new StringBuilder("{");
        boolean first = true;
        for (Map.Entry<String, String> entry : fields.entrySet()) {
            if (!first) {
                builder.append(',');
            }
            first = false;
            builder.append('"').append(escape(entry.getKey())).append("\":\"")
                    .append(escape(entry.getValue())).append('"');
        }
        return builder.append('}').toString();
    }

    /**
     * 从响应文本中取出一个顶层字符串字段。
     *
     * <p><b>为什么只做浅层提取</b>：Gitea 与 GitLab 的响应都是浅层对象，
     * 需要的是「拿到一个标识」。为它引入完整 JSON 解析器，
     * 会让本类对「响应结构」产生不必要的假设。
     *
     * @param json  响应文本；不可为 {@code null}
     * @param field 字段名；不可为空白
     * @return 字段值；未找到时返回 {@code null}
     */
    static String extractField(String json, String field) {
        if (json == null) {
            return null;
        }
        String marker = "\"" + field + "\"";
        int keyIndex = json.indexOf(marker);
        if (keyIndex < 0) {
            return null;
        }
        int colonIndex = json.indexOf(':', keyIndex + marker.length());
        if (colonIndex < 0) {
            return null;
        }
        int valueStart = colonIndex + 1;
        while (valueStart < json.length() && Character.isWhitespace(json.charAt(valueStart))) {
            valueStart++;
        }
        if (valueStart >= json.length()) {
            return null;
        }
        if (json.charAt(valueStart) == '"') {
            int valueEnd = json.indexOf('"', valueStart + 1);
            if (valueEnd < 0) {
                return null;
            }
            return unescape(json.substring(valueStart + 1, valueEnd));
        }
        int valueEnd = valueStart;
        while (valueEnd < json.length() && ",}]".indexOf(json.charAt(valueEnd)) < 0) {
            valueEnd++;
        }
        String value = json.substring(valueStart, valueEnd).trim();
        return value.isEmpty() ? null : value;
    }

    /**
     * 构造一个有序字段集合。
     *
     * @return 字段集合
     */
    static Map<String, String> fields() {
        return new LinkedHashMap<>();
    }

    /**
     * 转义 JSON 字符串中的特殊字符。
     *
     * @param value 原始值；不可为 {@code null}
     * @return 转义后的值
     */
    private static String escape(String value) {
        return value.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r")
                .replace("\t", "\\t");
    }

    /**
     * 还原 JSON 转义。
     *
     * @param value 转义后的值；不可为 {@code null}
     * @return 原始值
     */
    private static String unescape(String value) {
        return value.replace("\\\"", "\"")
                .replace("\\n", "\n")
                .replace("\\r", "\r")
                .replace("\\t", "\t")
                .replace("\\\\", "\\");
    }
}
