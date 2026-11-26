package io.github.itaudio.agentplatform.adapter.security.http;

import io.github.itaudio.agentplatform.spec.PortImplementationIds;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import io.github.itaudio.agentplatform.spi.security.ThreatScannerPort;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * HTTP 威胁扫描适配器 —— 威胁扫描端口的<b>生产实现</b>。
 *
 * <p><b>为什么走 HTTP 开放接口而不是厂商 SDK</b>：
 * 外部审计服务通常只提供 HTTP 接口，
 * 而厂商 SDK 会把厂商类型拖进平台签名。
 *
 * <p><b>fail-close 在本实现有两条具体出口</b>：
 * <ol>
 *   <li>服务端不可达 / 返回非 2xx → 构造
 *       {@link ScanOutcome#denyDueToFailure(String)}；</li>
 *   <li>服务端返回的结论缺字段 → 同样按失败拒绝。</li>
 * </ol>
 * <b>没有第三条指向放行的路径</b> ——
 * 放行只可能来自服务端明确返回的「允许」结论。
 *
 * <p><b>零第三方依赖</b>：只用 JDK 类型与 spi 契约。
 */
public final class HttpThreatScannerAdapter implements ThreatScannerPort {

    /** 实现标识。 */
    public static final String IMPLEMENTATION_ID = PortImplementationIds.SECURITY_THREAT_HTTP;

    /** 端口标识。 */
    public static final String PORT_ID = ThreatScannerPort.PORT_ID;

    /** 默认请求超时。 */
    public static final Duration DEFAULT_REQUEST_TIMEOUT = Duration.ofSeconds(5);

    /** 默认策略来源标识 —— 远端策略的具体版本由服务端在响应中给出。 */
    public static final String DEFAULT_POLICY_SOURCE = "external-audit-service";

    /** 审计服务基址。 */
    private final URI baseUri;

    /** 访问凭据；为空表示不需要凭据。 */
    private final String accessToken;

    /** 单次请求超时。 */
    private final Duration requestTimeout;

    /** HTTP 客户端。 */
    private final HttpClient httpClient;

    /**
     * 以基址构造。
     *
     * @param baseUri 审计服务基址；不可为 {@code null}
     */
    public HttpThreatScannerAdapter(String baseUri) {
        this(baseUri, null, DEFAULT_REQUEST_TIMEOUT);
    }

    /**
     * 以基址、凭据与超时构造。
     *
     * @param baseUri        审计服务基址；不可为 {@code null}
     * @param accessToken    访问凭据；为空表示不需要凭据
     * @param requestTimeout 单次请求超时；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public HttpThreatScannerAdapter(
            String baseUri, String accessToken, Duration requestTimeout) {
        if (baseUri == null || baseUri.isBlank()) {
            throw new IllegalArgumentException("审计服务基址不能为空");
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
    public PortCapability capability() {
        return new PortCapability(Map.of(DEGRADED, "false"));
    }

    @Override
    public ScanOutcome scanInput(String content) {
        return scan(content, "input");
    }

    @Override
    public ScanOutcome scanOutput(String content) {
        return scan(content, "output");
    }

    @Override
    public String policySource() {
        return DEFAULT_POLICY_SOURCE;
    }

    @Override
    public List<String> activePolicies() {
        return List.of();
    }

    /**
     * 执行一次扫描。
     *
     * @param content 待扫描内容
     * @param direction 扫描方向（{@code input} 或 {@code output}）
     * @return 扫描结论
     */
    private ScanOutcome scan(String content, String direction) {
        if (content == null) {
            throw new IllegalArgumentException("待扫描内容不能为空");
        }
        String body = "{\"direction\":\"" + direction + "\",\"content\":\""
                + escapeJson(content) + "\"}";
        HttpRequest.Builder builder = HttpRequest.newBuilder(resolve("/scan"))
                .timeout(requestTimeout)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        if (accessToken != null && !accessToken.isBlank()) {
            builder.header("Authorization", "Bearer " + accessToken);
        }
        HttpResponse<String> response;
        try {
            response = httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        } catch (IOException exception) {
            // fail-close —— 服务端不可达即拒绝。
            return ScanOutcome.denyDueToFailure(
                    "审计服务不可达: " + exception.getMessage());
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return ScanOutcome.denyDueToFailure("审计服务调用被中断");
        }
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            return ScanOutcome.denyDueToFailure(
                    "审计服务返回状态码 " + response.statusCode());
        }
        return decodeConclusion(response.body());
    }

    /**
     * 解析审计服务的结论。
     *
     * <p><b>缺字段即按失败拒绝</b>：
     * 一个缺了「是否放行」或「理由」的响应，
     * 无法证明它是一个有效结论 ——
     * 按失败处理比「乐观地当作放行」安全得多。
     *
     * @param body 响应体 JSON 文本
     * @return 扫描结论
     */
    private static ScanOutcome decodeConclusion(String body) {
        Boolean allowed = readBoolean(body, "allowed");
        String reason = readString(body, "reason");
        String policyId = readString(body, "policyId");
        if (allowed == null) {
            return ScanOutcome.denyDueToFailure("审计服务响应缺少 allowed 字段");
        }
        if (reason == null || reason.isBlank()) {
            return ScanOutcome.denyDueToFailure("审计服务响应缺少 reason 字段");
        }
        if (allowed) {
            return policyId == null || policyId.isBlank()
                    ? ScanOutcome.allow()
                    : ScanOutcome.allow(policyId);
        }
        if (policyId == null || policyId.isBlank()) {
            return ScanOutcome.denyDueToFailure("审计服务拒绝结论缺少 policyId 字段");
        }
        return ScanOutcome.deny(reason, policyId);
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
     * 从 JSON 文本中读出第一个指定键的布尔值。
     *
     * @param json JSON 文本
     * @param key  键名
     * @return 布尔值；未找到时返回 {@code null}
     */
    private static Boolean readBoolean(String json, String key) {
        String marker = "\"" + key + "\"";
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
        if (json.startsWith("true", valueStart)) {
            return Boolean.TRUE;
        }
        if (json.startsWith("false", valueStart)) {
            return Boolean.FALSE;
        }
        return null;
    }

    /**
     * 转义 JSON 字符串内容。
     *
     * @param raw 原始文本
     * @return 转义后的文本（不含首尾引号）
     */
    private static String escapeJson(String raw) {
        StringBuilder escaped = new StringBuilder(raw.length());
        for (int index = 0; index < raw.length(); index++) {
            char character = raw.charAt(index);
            switch (character) {
                case '"' -> escaped.append("\\\"");
                case '\\' -> escaped.append("\\\\");
                case '\n' -> escaped.append("\\n");
                case '\r' -> escaped.append("\\r");
                case '\t' -> escaped.append("\\t");
                default -> escaped.append(character);
            }
        }
        return escaped.toString();
    }
}
