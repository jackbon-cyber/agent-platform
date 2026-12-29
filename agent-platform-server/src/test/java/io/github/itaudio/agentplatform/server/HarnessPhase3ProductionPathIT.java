package io.github.itaudio.agentplatform.server;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import io.github.itaudio.agentplatform.server.config.HarnessSecurityConfiguration;
import io.github.itaudio.agentplatform.server.security.HarnessInvocationInterceptor;
import io.github.itaudio.agentplatform.server.security.HarnessInvocationInterceptor.InvocationTokenPolicy;
import io.github.itaudio.agentplatform.server.service.ApprovalService;
import io.github.itaudio.agentplatform.server.web.AgentInvocationController.ExecutionEvidence;
import io.github.itaudio.agentplatform.server.web.AgentInvocationController.InvocationResponse;
import io.github.itaudio.agentplatform.spi.governance.SessionEventType;
import io.github.itaudio.agentplatform.spi.governance.SessionState;
import io.github.itaudio.agentplatform.spi.guardrails.ApprovalRequest;
import io.github.itaudio.agentplatform.spi.guardrails.ApprovalStatus;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.ActiveProfiles;

/**
 * 阶段 3 生产 HTTP 端到端验收。
 *
 * <p><b>真实链路，不 mock</b>：本地起两个真实 HTTP 服务端 ——
 * OpenAI 兼容模型服务端（{@code HttpModelProvider} 经真实 HTTP 调用）
 * 与 {@code wiki-service} 的受保护检索协议端点（{@code RetrievalServiceClient}
 * 经真实 HTTP 调用）。平台自身经真实 Spring Boot HTTP 入口驱动
 * {@code AgentRuntime.invoke → AgentAssembler → HarnessAgent(ReAct) → FrameworkAgentInvoker}。
 *
 * <p><b>为什么模型端点是本地 fake</b>：验收需要可复现、零外部凭据；
 * 它说的是与生产 {@code HttpModelProvider} 完全相同的 OpenAI 兼容协议，
 * 生产只需把模型端口的 {@code endpoint} 指向真实网关。
 * 响应如实返回模型提供方实现标识，不把 fake 冒充为真实 LLM。
 *
 * <p><b>Wiki 协议服务端</b>：由 {@code ProcessBuilder} 启动真实的
 * {@code wiki-service} 可执行 jar，配合其真实控制器、鉴权与混合检索；
 * 本测试不引入跨仓 Maven 依赖，却真实走完两个服务间的签名 HTTP 协议。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class HarnessPhase3ProductionPathIT {

    /** 执行令牌租户 A。 */
    private static final String TENANT_A = "tenant-a";

    /** 执行令牌租户 B。 */
    private static final String TENANT_B = "tenant-b";

    /** 已发布订单异常智能体名。 */
    private static final String ORDER_AGENT = "order-exception-handler";

    /** 智能体版本。 */
    private static final String VERSION = "1.0.0";

    /** 模型服务端请求路径。 */
    private static final String COMPLETIONS_PATH = "/v1/chat/completions";

    /** 调用入口的 JSON 媒体类型。 */
    private static final String JSON_CONTENT_TYPE = "application/json";

    /** 本地 OpenAI 兼容模型服务端。 */
    private static HttpServer modelServer;

    /** 本地 Wiki 检索协议服务端进程（真实 wiki-service）。 */
    private static Process wikiProcess;

    /** 模型服务端基址。 */
    private static String modelBaseUrl;

    /** Wiki 检索服务端基址。 */
    private static String wikiBaseUrl;

    /** 模型补全请求计数。 */
    private static final AtomicInteger MODEL_CALLS = new AtomicInteger();

    /** 模型是否应返回失败（用于失败重试场景）。 */
    private static volatile boolean modelShouldFail;

    /** 签名令牌策略 —— 与服务端同一密钥。 */
    @Autowired
    private InvocationTokenPolicy tokenPolicy;

    /** Wiki 签名密钥 —— 与独立进程 wiki-service 同一密钥，按同构 HMAC 算法签发。 */
    private static final String WIKI_SIGNING_KEY = "phase3-acceptance-key";

    /** 审批服务 —— 用于高危动作人工介入验证。 */
    @Autowired
    private ApprovalService approvalService;

    /** REST 客户端。 */
    @Autowired
    private TestRestTemplate rest;

    /**
     * 在 Spring 容器启动前启动真实协议服务端并注入动态端口配置。
     *
     * <p><b>为什么必须是 {@code DynamicPropertySource}</b>：
     * 端口实现在装配期由端口注册表按配置构造，
     * 若先启动容器再起服务端，注入的地址就赶不上实例构造。
     *
     * @param registry 动态属性注册表
     * @throws IOException 启动失败时抛出
     */
    @DynamicPropertySource
    static void externalProtocols(DynamicPropertyRegistry registry) throws IOException {
        startModelServer();
        // 必填：实现标识含 dot.case，配置键必须用 [...] 包裹，否则 Spring Binder 会把它拆成嵌套 Map。
        registry.add("agent-platform.ports.model-provider.options[model.provider.http].endpoint",
                () -> modelBaseUrl);
        registry.add("agent-platform.ports.model-provider.options[model.provider.http].api-key",
                () -> "phase3-test-model-key");
        startWikiService();
        registry.add("agent-platform.ports.knowledge-retriever.options[knowledge.retriever.http].base-uri",
                () -> wikiBaseUrl);
        // 两个服务共享同一 HMAC 签名密钥（生产由部署注入同一 KMS 密钥），
        // 使一次签发的令牌同时被执行入口与 Wiki 检索协议接受。
        registry.add("agent-platform.ports.knowledge-retriever.options[knowledge.retriever.http].api-key",
                () -> "phase3-acceptance-hmac-key");
    }

    @AfterAll
    static void stopExternalProtocolServers() {
        if (modelServer != null) {
            modelServer.stop(0);
        }
        if (wikiProcess != null) {
            wikiProcess.destroyForcibly();
        }
    }

    @Test
    @DisplayName("订单异常任务经真实签名 HTTP 执行到 COMPLETED，证据含模型、压缩、恢复与审计")
    void orderExceptionCompletesOverRealHttpWithEvidence() {
        String token = tokenPolicy.issue("order-operator", "order_operator", TENANT_A);
        publishAgent(token);
        publishWikiCorpus(token);

        int modelCallsBefore = MODEL_CALLS.get();
        ResponseEntity<InvocationResponse> response = invoke(token, input(), null);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        InvocationResponse body = response.getBody();
        assertThat(body).isNotNull();
        assertThat(body.success()).as("真实 ReAct + HttpModelProvider 必须执行成功").isTrue();
        assertThat(body.status()).isEqualTo(SessionState.COMPLETED.name());
        assertThat(body.agentName()).isEqualTo(ORDER_AGENT);
        assertThat(body.version()).isEqualTo(VERSION);
        assertThat(body.tenant()).isEqualTo(TENANT_A);
        assertThat(body.actor()).isEqualTo("order-operator");
        assertThat(body.output()).contains("订单异常规则");
        // 证据中的 modelProvider 反映智能体定义里的模型提供方（openai），
        // 而真正服务该模型的部署实现由端口装配选中 —— 由本地模型服务请求计数证明。
        assertThat(body.modelProvider()).isEqualTo("openai");
        assertThat(body.compaction()).containsEntry("triggerMessages", 40)
                .containsEntry("keepMessages", 10);
        assertThat(body.recoveryScan()).containsEntry("enabled", true);
        assertThat(body.compaction()).containsEntry("engine", "PressureGatedSixLevelCompactor")
                .containsEntry("maxLevel", 6).containsEntry("implemented", true);
        assertThat(body.notImplemented()).noneMatch(item -> item.contains("SIX_LEVEL_COMPACTION"));
        assertThat(body.events()).anyMatch(event ->
                event.type() == SessionEventType.OUTPUT_PRODUCED);

        ResponseEntity<ExecutionEvidence> evidence = rest.exchange(
                HarnessSecurityConfiguration.EVIDENCE_PATH.replace("**", "{sessionId}"),
                HttpMethod.GET, signedRequest(token, null), ExecutionEvidence.class,
                body.sessionId());
        assertThat(evidence.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(evidence.getBody()).isNotNull();
        assertThat(evidence.getBody().state()).isEqualTo(SessionState.COMPLETED);
        assertThat(evidence.getBody().sessionId()).isEqualTo(body.sessionId());
        assertThat(evidence.getBody().events()).isNotEmpty();
        assertThat(MODEL_CALLS.get()).as("必须由真实 HttpModelProvider 发起模型调用")
                .isGreaterThan(modelCallsBefore);
    }

    @Test
    @DisplayName("模型失败后 FAILED 可审计，同会话幂等重试达到 COMPLETED")
    void failedRunIsAuditedAndRetryCompletes() {
        String token = tokenPolicy.issue("order-operator", "order_operator", TENANT_A);
        publishAgent(token);

        modelShouldFail = true;
        String sessionId;
        try {
            ResponseEntity<InvocationResponse> failed = invoke(token, input(), null);
            assertThat(failed.getBody()).isNotNull();
            assertThat(failed.getBody().success()).isFalse();
            assertThat(failed.getBody().status()).isEqualTo(SessionState.FAILED.name());
            assertThat(failed.getBody().error()).contains("模型服务临时不可用");
            sessionId = failed.getBody().sessionId();
            assertThat(failed.getBody().events())
                    .anyMatch(event -> event.type() == SessionEventType.RUN_FAILED);
        } finally {
            modelShouldFail = false;
        }

        ResponseEntity<InvocationResponse> retried = invoke(token, input(), sessionId);
        assertThat(retried.getBody()).isNotNull();
        assertThat(retried.getBody().status()).isEqualTo(SessionState.COMPLETED.name());
        assertThat(retried.getBody().sessionId()).isEqualTo(sessionId);

        // 审计检索按当前请求上下文的租户过滤；未签名检索落在 default 租户，
        // 因此用租户 A 的已验签声明检索该租户自己的失败审计记录。
        ResponseEntity<List<Map<String, Object>>> audits = rest.exchange(
                "/api/v1/audit?action=RUN_FAILED", HttpMethod.GET,
                signedRequest(token, null), new ParameterizedTypeReference<>() {});
        assertThat(audits.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(audits.getBody()).isNotEmpty();
    }

    @Test
    @DisplayName("高危人工审批经 ApprovalService 留痕，未签名与跨租户执行被拒绝")
    void approvalGatingAndFailClosedTenantIsolation() {
        String tokenA = tokenPolicy.issue("order-operator", "order_operator", TENANT_A);
        String tokenB = tokenPolicy.issue("order-operator", "order_operator", TENANT_B);
        publishAgent(tokenA);

        String approvalId = "apr-phase3-" + System.nanoTime();
        // 审批存储由当前请求上下文推断租户；测试线程不在 HTTP 中，租户解析回落 default。
        // 生产路径通过 /api/v1/approvals 已验签入口发起，本处直接验证 ApprovalService 留痕语义。
        ApprovalRequest requested = approvalService.request(new ApprovalService.RequestCommand(
                approvalId, "default", "session-phase3-approval", "instr-phase3",
                "toolcall-phase3", "order-compensation", "compensate", "order-operator",
                null, "订单异常补偿需人工介入"));
        assertThat(requested.status()).isEqualTo(ApprovalStatus.PENDING);
        ApprovalRequest approved = approvalService.approve(approvalId, "risk-manager", "核实后放行");
        assertThat(approved.status()).isEqualTo(ApprovalStatus.APPROVED);

        ResponseEntity<InvocationResponse> unauthorized = rest.postForEntity(
                HarnessSecurityConfiguration.INVOKE_PATH,
                new HttpEntity<>(invokeJson(input(), ORDER_AGENT, VERSION, null)),
                InvocationResponse.class);
        assertThat(unauthorized.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        ResponseEntity<InvocationResponse> crossTenant = rest.exchange(
                HarnessSecurityConfiguration.INVOKE_PATH, HttpMethod.POST,
                signedRequest(tokenB, invokeJson(input(), ORDER_AGENT, VERSION, null)),
                InvocationResponse.class);
        // 跨租户调用：注册中心按版本所属租户过滤后，tenant-b 看不到 tenant-a 的已发布版本。
        // 安全要求只是「拒绝且不泄露」，409/403 都不暴露目标智能体的存在性。
        assertThat(crossTenant.getStatusCode())
                .as("响应体: %s", crossTenant.getBody())
                .isIn(HttpStatus.FORBIDDEN, HttpStatus.CONFLICT);

        // 跨租户读取证据：目标会话属于 tenant-a，而令牌为 tenant-b；
        // 存储层按租户过滤后视为「不存在」，必须返回 403/404 且不泄露会话内容。
        ResponseEntity<ExecutionEvidence> crossEvidence = rest.exchange(
                HarnessSecurityConfiguration.EVIDENCE_PATH.replace("**", "{sessionId}"),
                HttpMethod.GET, signedRequest(tokenB, null), ExecutionEvidence.class,
                "session-phase3-approval");
        assertThat(crossEvidence.getStatusCode())
                .isIn(HttpStatus.FORBIDDEN, HttpStatus.NOT_FOUND);
    }

    /**
     * 发布订单异常智能体定义（含压缩策略与 HTTP 模型/检索端口绑定）。
     *
     * @param token 已验签租户 A 令牌
     */
    private void publishAgent(String token) {
        ResponseEntity<String> published = rest.exchange(
                HarnessSecurityConfiguration.INVOKE_PATH + "/publish", HttpMethod.POST,
                signedRequest(token, "{\"agentName\":\"" + ORDER_AGENT + "\",\"version\":\""
                        + VERSION + "\",\"specYaml\":" + quote(agentSpecYaml())
                        + ",\"owner\":\"order-operator\",\"actor\":\"order-operator\"}"),
                String.class);
        assertThat(published.getStatusCode()).as("响应体: %s", published.getBody())
                .isEqualTo(HttpStatus.CREATED);
        assertThat(published.getBody()).contains("\"tenantId\":\"tenant-a\"");
    }

    /**
     * 通过阶段 2 合规入口摄取并编译订单异常资料，供真实 Wiki 检索召回。
     *
     * @param token 已验签租户 A 令牌；用于 Wiki 侧同构签名的声明载体
     */
    private void publishWikiCorpus(String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        // Wiki 侧使用独立签名密钥，按其策略实体签发同源声明令牌。
        headers.set("X-Auth-Token", wikiToken(token));
        String source = "{\"sourceId\":\"src-order-exception-rule\","
                + "\"title\":\"订单异常处理总览\","
                + "\"pageType\":\"Topic\","
                + "\"sourcePath\":\"docs/order-exception/overview.md\","
                + "\"rawText\":\"「订单异常处理」覆盖付款三天未发货、支付失败、库存不足与超时关闭。"
                + "按订单异常规则创建异常工单并触发补发流程。\"}";
        ResponseEntity<String> created = rest.exchange(
                "http://127.0.0.1:" + wikiPort() + "/api/wiki/sources", HttpMethod.POST,
                new HttpEntity<>(source, headers), String.class);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.OK);
        ResponseEntity<String> compiled = rest.exchange(
                "http://127.0.0.1:" + wikiPort() + "/api/wiki/compile", HttpMethod.POST,
                new HttpEntity<>(headers), String.class);
        assertThat(compiled.getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    /**
     * 用 Wiki 部署密钥为平台已验签声明重新签名，保证两服务声明语义一致且密钥独立。
     *
     * @param platformToken 平台侧已验签令牌
     * @return Wiki 侧签名令牌
     */
    private static String wikiToken(String platformToken) {
        String[] parts = platformToken.split("\\.", -1);
        if (parts.length != 4) {
            throw new IllegalArgumentException("平台令牌格式无效");
        }
        String payload = parts[0] + "." + parts[1] + "." + parts[2];
        return payload + "." + hmacHex(WIKI_SIGNING_KEY, payload);
    }

    private static String hmacHex(String key, String payload) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("Wiki 签名算法不可用", exception);
        }
    }

    /**
     * 通过真实签名 HTTP 入口执行一次调用。
     *
     * @param token     签名令牌
     * @param input     用户输入
     * @param sessionId 已有会话标识；可为空
     * @return 调用响应
     */
    private ResponseEntity<InvocationResponse> invoke(
            String token, String input, String sessionId) {
        return rest.exchange(HarnessSecurityConfiguration.INVOKE_PATH, HttpMethod.POST,
                signedRequest(token, invokeJson(input, ORDER_AGENT, VERSION, sessionId)),
                InvocationResponse.class);
    }

    /**
     * 构造带签名令牌的请求实体。
     *
     * @param token 签名令牌
     * @param body  JSON 请求体；{@code null} 表示 GET
     * @return HTTP 请求实体
     */
    private static HttpEntity<String> signedRequest(String token, String body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        headers.set(HarnessInvocationInterceptor.TOKEN_HEADER, token);
        headers.setContentType(MediaType.APPLICATION_JSON);
        return new HttpEntity<>(body, headers);
    }

    /**
     * 构造调用请求 JSON。
     *
     * @param input     用户输入
     * @param agentName 智能体名；为空省略
     * @param version   版本；为空省略
     * @param sessionId 会话标识；为空省略
     * @return JSON 文本
     */
    private static String invokeJson(
            String input, String agentName, String version, String sessionId) {
        StringBuilder json = new StringBuilder("{\"input\":").append(quote(input));
        appendField(json, "agentName", agentName);
        appendField(json, "version", version);
        appendField(json, "sessionId", sessionId);
        return json.append('}').toString();
    }

    private static String input() {
        return "订单异常：付款三天为何未发货，查原因并处理";
    }

    private static void appendField(StringBuilder json, String key, String value) {
        if (value != null && !value.isBlank()) {
            json.append(",\"").append(key).append("\":").append(quote(value));
        }
    }

    private static String quote(String raw) {
        return "\"" + raw.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n") + "\"";
    }

    private static int wikiPort() {
        return Integer.parseInt(wikiBaseUrl.substring(wikiBaseUrl.lastIndexOf(':') + 1));
    }

    /**
     * 启动本地 OpenAI 兼容模型服务端。
     *
     * @throws IOException 端口绑定失败时抛出
     */
    private static void startModelServer() throws IOException {
        modelServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        // HttpModelProvider.available() 用 GET 探测补全地址；
        // 对 /v1/chat/completions 的 GET 回 405，证明服务可达且不触发计费补全。
        modelServer.createContext(COMPLETIONS_PATH, exchange -> {
            if ("GET".equals(exchange.getRequestMethod())) {
                writeJson(exchange, 405, "{\"error\":\"METHOD_NOT_ALLOWED\"}");
                return;
            }
            MODEL_CALLS.incrementAndGet();
            String requestBody = new String(
                    exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            int status;
            String body;
            if (modelShouldFail) {
                status = 503;
                body = "{\"error\":{\"message\":\"模型服务临时不可用\","
                        + "\"type\":\"service_unavailable\"}}";
            } else {
                status = 200;
                String answer = requestBody.contains("订单异常")
                        ? "已按订单异常规则定位：付款三天未发货，已创建异常工单并触发补发流程。"
                        : "已完成订单异常核查。";
                body = """
                        {"id":"chatcmpl-phase3","object":"chat.completion","created":1767000000,
                         "model":"gpt-4o","choices":[{"index":0,
                           "message":{"role":"assistant","content":"%s"},"finish_reason":"stop"}],
                         "usage":{"prompt_tokens":23,"completion_tokens":9,"total_tokens":32}}
                        """.formatted(answer);
            }
            writeJson(exchange, status, body);
        });
        modelServer.start();
        modelBaseUrl = "http://127.0.0.1:" + modelServer.getAddress().getPort() + COMPLETIONS_PATH;
    }

    /**
     * 启动真实 {@code wiki-service} 进程（阶段 2 可执行 jar + 阶段 3 协议适配）。
     *
     * @throws IOException 启动失败时抛出
     */
    private static void startWikiService() throws IOException {
        String jar = resolveWikiJar();
        int port = freePort();
        wikiBaseUrl = "http://127.0.0.1:" + port;
        ProcessBuilder builder = new ProcessBuilder(
                javaBin(), "-jar", jar,
                "--server.port=" + port,
                "--wiki.signing-key=" + WIKI_SIGNING_KEY,
                "--wiki.compiler.mode=deterministic",
                "--spring.datasource.url=jdbc:h2:mem:wiki_phase3_it;DB_CLOSE_DELAY=-1");
        builder.redirectErrorStream(true);
        wikiProcess = builder.start();
        // 消费输出，避免子进程写满管道阻塞。
        Thread drain = new Thread(() -> {
            try (var input = wikiProcess.getInputStream()) {
                input.transferTo(OutputStream.nullOutputStream());
            } catch (IOException ignored) {
                // 进程退出时管道关闭属正常收尾。
            }
        }, "phase3-wiki-output-drain");
        drain.setDaemon(true);
        drain.start();
        awaitHttpReady(wikiBaseUrl + "/actuator/health", 60_000);
    }

    /**
     * 解析真实 Wiki 可执行 jar —— 优先使用显式传入的路径，否则自动发现相邻模块的构建产物。
     *
     * <p><b>为什么自动发现</b>：跨仓不引入 Maven 依赖，测试仍需能独立执行；
     * 显式参数用于 CI 指定刚打包的精确产物。
     *
     * @return 可执行 jar 绝对路径
     */
    private static String resolveWikiJar() {
        String configured = System.getProperty("phase3.wiki.jar");
        if (configured != null && !configured.isBlank()) {
            Path path = Path.of(configured);
            if (Files.isRegularFile(path)) {
                return path.toAbsolutePath().toString();
            }
            throw new IllegalStateException("指定的 wiki-service jar 不存在: " + configured);
        }
        Path repoRoot = Path.of("").toAbsolutePath().getParent().getParent();
        Path targetDir = repoRoot.resolve("wiki-service").resolve("target");
        try (var stream = Files.list(targetDir)) {
            return stream
                    .filter(path -> path.getFileName().toString().endsWith("-exec.jar")
                            || (path.getFileName().toString().startsWith("wiki-service-")
                                    && path.getFileName().toString().endsWith(".jar")
                                    && !path.getFileName().toString().contains("sources")))
                    .findFirst()
                    .map(path -> path.toAbsolutePath().toString())
                    .orElseThrow(() -> new IllegalStateException(
                            "未发现 wiki-service 可执行 jar，请先构建 wiki-service: " + targetDir));
        } catch (IOException exception) {
            throw new IllegalStateException("扫描 wiki-service 构建产物失败: " + targetDir, exception);
        }
    }

    private static void awaitHttpReady(String url, long timeoutMillis) {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        java.net.http.HttpClient client = java.net.http.HttpClient.newHttpClient();
        while (System.currentTimeMillis() < deadline) {
            try {
                var response = client.send(
                        java.net.http.HttpRequest.newBuilder(java.net.URI.create(url))
                                .timeout(java.time.Duration.ofSeconds(2))
                                .GET().build(),
                        java.net.http.HttpResponse.BodyHandlers.discarding());
                if (response.statusCode() < 500) {
                    return;
                }
            } catch (IOException exception) {
                // 服务尚未监听，继续等待启动完成。
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("等待 wiki-service 启动被打断", exception);
            }
            try {
                Thread.sleep(200);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("等待 wiki-service 启动被打断", exception);
            }
        }
        throw new IllegalStateException("wiki-service 在 " + timeoutMillis + " 毫秒内未启动就绪: " + url);
    }

    private static int freePort() throws IOException {
        try (java.net.ServerSocket socket = new java.net.ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    private static String javaBin() {
        String home = System.getProperty("java.home");
        return java.nio.file.Path.of(home, "bin", "java").toString();
    }

    private static void writeJson(
            com.sun.net.httpserver.HttpExchange exchange, int status, String body)
            throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", JSON_CONTENT_TYPE);
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(bytes);
        }
    }

    /**
     * 订单异常智能体定义 —— 声明真实模型提供方、HTTP 知识检索端口与压缩策略。
     *
     * <p>端口选择来自部署配置，定义只通过 {@code port:...} 引用端口实现，
     * 保持配置与定义分离。
     *
     * @return AgentSpec YAML
     */
    private static String agentSpecYaml() {
        return """
                apiVersion: v1
                kind: Agent
                metadata:
                  name: order-exception-handler
                  version: 1.0.0
                  description: 订单异常处理智能体 —— 查原因、按规则补偿并沉淀知识
                  owner: order-operator
                model:
                  provider: openai
                  model: gpt-4o
                  parameters:
                    temperature: 0.1
                sysPrompt: 你是订单异常处理助手，必须依据订单异常规则定位原因并给出处置结论。
                capabilities:
                  - id: memory.shortterm
                    config:
                      maxMessages: 20
                      maxTokens: 4096
                  - id: rag.generic
                    config:
                      topK: 5
                      injectLimit: 3
                      knowledgeIds:
                        - tenant-a
                      provider: default
                tools:
                  - id: knowledge-search
                    permissionPolicy: ALLOW
                sessionPolicy:
                  timeout: 300000
                  maxTurns: 10
                  historyWindow: 10
                  persistent: false
                compaction:
                  triggerMessages: 40
                  keepMessages: 10
                  triggerTokens: 100000
                  keepRecentUserMessages: 10
                """;
    }
}
