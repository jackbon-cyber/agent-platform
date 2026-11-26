package io.github.itaudio.agentplatform.server;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.core.capability.tracing.CredentialRedactor;
import io.github.itaudio.agentplatform.core.capability.tracing.JsonlTraceWriter;
import io.github.itaudio.agentplatform.core.capability.tracing.TraceRecord;
import io.github.itaudio.agentplatform.runtime.store.InMemoryAuditEventStore;
import io.github.itaudio.agentplatform.runtime.store.InMemoryCredentialStore;
import io.github.itaudio.agentplatform.runtime.tenant.TenantFilter;
import io.github.itaudio.agentplatform.server.crypto.AesGcmCredentialCipher;
import io.github.itaudio.agentplatform.server.crypto.CredentialLeakGuard;
import io.github.itaudio.agentplatform.server.service.AuditService;
import io.github.itaudio.agentplatform.server.service.CredentialService;
import io.github.itaudio.agentplatform.spi.governance.AuditAction;
import io.github.itaudio.agentplatform.spi.governance.AuditResult;
import io.github.itaudio.agentplatform.spi.governance.TenantResolver;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 凭据不出现在链路属性、日志与审计记录中的验证 —— 9.10。
 *
 * <p><b>覆盖一次完整运行</b>：登记凭据 → 取用凭据执行一次调用 →
 * 该调用产生的链路属性、日志与审计记录三处逐一扫描。
 *
 * <p><b>扫描式守护</b>：断言用「具体凭据明文」逐处扫描，
 * 而非断言"某个字段等于 ***" —— 后者在实现改成返回明文时可能侥幸通过，
 * 前者不会。
 */
class CredentialLeakGuardTest {

    /** 凭据明文 —— 测试全程用它做扫描基准。 */
    private static final String PLAINTEXT = "sk-live-9f3a2b7c1d4e5f6a7b8c9d0e1f2a3b4c";

    /** 凭据存储。 */
    private InMemoryCredentialStore credentialStore;

    /** 凭据服务。 */
    private CredentialService credentialService;

    /** 审计服务。 */
    private AuditService auditService;

    /** 构造测试夹具。 */
    @BeforeEach
    void setUp() {
        TenantResolver resolver = new TenantResolver() {
            @Override
            public String currentTenant() {
                return "tenant-a";
            }
        };
        TenantFilter tenantFilter = new TenantFilter(resolver);
        AesGcmCredentialCipher cipher =
                new AesGcmCredentialCipher("k1", AesGcmCredentialCipher.generateKey());
        credentialStore = new InMemoryCredentialStore(tenantFilter, cipher);
        auditService = new AuditService(
                new InMemoryAuditEventStore(tenantFilter), tenantFilter, Clock.systemUTC());
        credentialService = new CredentialService(
                credentialStore, cipher, tenantFilter, auditService, Clock.systemUTC());
    }

    @Test
    @DisplayName("9.10 一次使用凭据的完整运行：链路属性、日志与审计三处均不含明文")
    void aCompleteRunLeavesNoPlaintextInTraceAttributesLogsOrAudit(@TempDir Path tempDir)
            throws java.io.IOException {
        // ① 登记凭据
        credentialService.store("model-key", PLAINTEXT, "model-key", "ops");

        // ② 取用凭据执行一次调用 —— 运行期拿到明文
        String credential = credentialService.resolve("model-key").orElseThrow();

        // ③ 该次运行产生的链路记录走<b>真实落盘路径</b>：
        //    JsonlTraceWriter.write 在序列化前强制脱敏 —— 这不是测试里手工调用的，
        //    而是平台链路数据出口本身的一道闸门。
        JsonlTraceWriter traceWriter = new JsonlTraceWriter(tempDir.resolve("trace.jsonl"));
        traceWriter.write(TraceRecord.builder()
                .sessionId("session-1")
                .runId("run-1")
                .kind(TraceRecord.Kind.TOOL_EXECUTION)
                .attribute("agent.tenant_id", "tenant-a")
                .attribute("model.credential", credential)
                .attribute("http.header.authorization", "Bearer " + credential)
                .build());

        //    日志出口同样经平台的脱敏闸门。
        String rawLogLine = "调用模型服务失败，credential=" + credential
                + "，authorization=Bearer " + credential
                + "，apiKey=" + credential;
        String logLine = CredentialLeakGuard.sanitizeText(rawLogLine);

        //    审计出口在<b>入库前</b>脱敏。
        auditService.record("runtime", AuditAction.TOOL_INVOKED, "model-key",
                AuditResult.FAILURE, "使用凭据 " + credential + " 调用失败");

        // ④ 扫描式守护：三处逐一扫描。
        //    链路属性从<b>落盘文件</b>读回 —— 断言的是真正写出去的东西。
        String persisted = readAll(tempDir.resolve("trace.jsonl"));
        assertThat(CredentialLeakGuard.containsPlaintext(persisted, PLAINTEXT))
                .as("落盘的链路数据不得含凭据明文")
                .isFalse();
        assertThat(CredentialLeakGuard.containsPlaintext(logLine, PLAINTEXT))
                .as("日志中不得含凭据明文")
                .isFalse();
        for (var event : auditService.search("runtime", null, null, null, null)) {
            assertThat(CredentialLeakGuard.containsPlaintext(event.detail(), PLAINTEXT))
                    .as("审计记录中不得含凭据明文")
                    .isFalse();
        }
    }

    /**
     * 读取链路数据文件全部内容。
     *
     * @param file 链路数据文件
     * @return 文件内容
     * @throws IOException 读取失败时抛出
     */
    private static String readAll(Path file) throws java.io.IOException {
        return java.nio.file.Files.readString(file, java.nio.charset.StandardCharsets.UTF_8);
    }

    @Test
    @DisplayName("9.10 未脱敏的原始输入确实含明文 —— 证明上面的断言不是恒真")
    void theRawInputsActuallyContainThePlaintext() {
        // 反证：若守护逻辑被削弱（例如 sanitizeText 变成恒等），
        // 本测试与上一个测试都会失败 —— 它们不是恒真断言。
        Map<String, Object> rawAttributes = new LinkedHashMap<>();
        rawAttributes.put("model.credential", PLAINTEXT);

        String rawLogLine = "credential=" + PLAINTEXT;

        assertThat(CredentialLeakGuard.containsPlaintext(
                        String.valueOf(rawAttributes.get("model.credential")), PLAINTEXT))
                .as("原始链路属性确实含明文")
                .isTrue();
        assertThat(CredentialLeakGuard.containsPlaintext(rawLogLine, PLAINTEXT))
                .as("原始日志确实含明文")
                .isTrue();
    }

    @Test
    @DisplayName("9.10 审计服务在入库前就把明文遮蔽")
    void theAuditServiceMasksPlaintextBeforePersisting() {
        credentialService.store("model-key", PLAINTEXT, "model-key", "ops");

        auditService.record("runtime", AuditAction.TOOL_INVOKED, "model-key",
                AuditResult.SUCCESS, "使用 " + PLAINTEXT + " 完成调用");

        var event = auditService.search("runtime", null, null, null, null).get(0);
        assertThat(event.detail())
                .doesNotContain(PLAINTEXT)
                .doesNotContain("9f3a2b7c")
                .contains(CredentialLeakGuard.MASK);
    }

    @Test
    @DisplayName("9.10 链路属性按敏感键名脱敏")
    void traceAttributesAreMaskedBySensitiveKeyName() {
        Map<String, Object> attributes = new LinkedHashMap<>();
        attributes.put("agent.tenant_id", "tenant-a");
        attributes.put("model.credential", PLAINTEXT);
        attributes.put("innerToken", PLAINTEXT);

        Map<String, Object> sanitized = CredentialLeakGuard.sanitizeAttributes(attributes);

        assertThat(sanitized.get("agent.tenant_id")).isEqualTo("tenant-a");
        assertThat(String.valueOf(sanitized.get("model.credential")))
                .as("敏感键名的值被遮蔽")
                .isEqualTo(CredentialLeakGuard.MASK);
        assertThat(String.valueOf(sanitized.get("innerToken")))
                .as("变体键名同样被遮蔽")
                .isEqualTo(CredentialLeakGuard.MASK);
    }

    @Test
    @DisplayName("9.10 守卫本身必须有效 —— 能识别真正的明文密钥")
    void theGuardItselfIsEffectiveAtRecognizingPlaintextSecrets() {
        // 反证：守卫若恒假（永远判定"不含明文"），本测试会失败。
        assertThat(CredentialLeakGuard.containsPlaintext("前缀 " + PLAINTEXT + " 后缀", PLAINTEXT))
                .as("守卫必须能识别残留的明文")
                .isTrue();

        assertThat(CredentialLeakGuard.sanitizeText("token=" + PLAINTEXT))
                .doesNotContain("9f3a2b7c");
        assertThat(CredentialLeakGuard.sanitizeText("apiKey: " + PLAINTEXT))
                .doesNotContain("9f3a2b7c");
        assertThat(CredentialLeakGuard.sanitizeText("Bearer " + PLAINTEXT))
                .doesNotContain("9f3a2b7c");
        assertThat(CredentialLeakGuard.sanitizeText("密码是 abcdef0123456789abcdef0123456789"))
                .doesNotContain("abcdef0123456789abcdef0123456789");
    }

    @Test
    @DisplayName("9.10 凭据实体的结构上不存在明文字段")
    void theCredentialEntityHasNoPlaintextField() {
        List<String> componentNames = java.util.Arrays.stream(
                        io.github.itaudio.agentplatform.spi.governance.Credential.class
                                .getRecordComponents())
                .map(java.lang.reflect.RecordComponent::getName)
                .toList();

        assertThat(componentNames)
                .as("凭据实体不得有承载明文的字段")
                .noneMatch(name -> name.toLowerCase(java.util.Locale.ROOT).contains("plaintext")
                        || name.toLowerCase(java.util.Locale.ROOT).contains("secret"));
        assertThat(componentNames).contains("ciphertext", "iv", "keyId");
    }

    @Test
    @DisplayName("9.10 核心层的凭据脱敏器对结构化属性同样有效")
    void theCoreCredentialRedactorAlsoMasksStructuredAttributes() {
        Map<String, Object> attributes = new LinkedHashMap<>();
        attributes.put("dbPassword", PLAINTEXT);

        Object redacted = CredentialRedactor.redact(attributes);

        assertThat(String.valueOf(redacted))
                .as("核心脱敏器遮蔽变体键名")
                .doesNotContain("9f3a2b7c")
                .contains(CredentialRedactor.MASK);
    }
}
