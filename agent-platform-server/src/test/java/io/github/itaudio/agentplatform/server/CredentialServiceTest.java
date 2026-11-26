package io.github.itaudio.agentplatform.server;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.runtime.store.InMemoryAuditEventStore;
import io.github.itaudio.agentplatform.runtime.store.InMemoryCredentialStore;
import io.github.itaudio.agentplatform.runtime.tenant.TenantFilter;
import io.github.itaudio.agentplatform.server.crypto.AesGcmCredentialCipher;
import io.github.itaudio.agentplatform.server.service.AuditService;
import io.github.itaudio.agentplatform.server.service.CredentialService;
import io.github.itaudio.agentplatform.spi.governance.Credential;
import io.github.itaudio.agentplatform.spi.governance.CredentialMetadata;
import io.github.itaudio.agentplatform.spi.governance.TenantResolver;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 凭据托管的验证 —— 9.8。
 */
class CredentialServiceTest {

    /** 凭据明文。 */
    private static final String PLAINTEXT = "sk-super-secret-value-0123456789";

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
        // 存储与服务必须共用同一个加密器 —— 否则密文用 A 加密、用 B 解密必然失败。
        AesGcmCredentialCipher cipher =
                new AesGcmCredentialCipher("k1", AesGcmCredentialCipher.generateKey());
        credentialStore = new InMemoryCredentialStore(tenantFilter, cipher);
        auditService = new AuditService(
                new InMemoryAuditEventStore(tenantFilter), tenantFilter, Clock.systemUTC());
        credentialService = new CredentialService(
                credentialStore, cipher, tenantFilter, auditService, Clock.systemUTC());
    }

    @Test
    @DisplayName("9.8 存储中的凭据是密文，不是明文")
    void theStoredCredentialIsCiphertextNotPlaintext() {
        credentialService.store("model-key", PLAINTEXT, "model-key", "ops");

        Credential stored = credentialStore.find("model-key").orElseThrow();

        assertThat(stored.ciphertext())
                .as("密文字段不得等于明文")
                .isNotEqualTo(PLAINTEXT);
        assertThat(stored.ciphertext())
                .as("密文不得包含明文片段")
                .doesNotContain("super-secret");
        assertThat(stored.iv()).isNotBlank();
        assertThat(stored.keyId()).isNotBlank();
        assertThat(credentialService.resolve("model-key"))
                .as("解密后能取回原值")
                .contains(PLAINTEXT);
    }

    @Test
    @DisplayName("9.8 查询凭据只返回元信息，不返回明文")
    void queryingACredentialReturnsMetadataOnly() {
        credentialService.store("model-key", PLAINTEXT, "model-key", "ops");

        CredentialMetadata metadata = credentialService.metadata("model-key").orElseThrow();

        assertThat(metadata.name()).isEqualTo("model-key");
        assertThat(metadata.type()).isEqualTo("model-key");
        assertThat(metadata.version()).isEqualTo(1L);
        // 元信息类型在结构上就没有承载凭据内容的字段 —— 反射断言把这一点钉死。
        for (java.lang.reflect.Method method : CredentialMetadata.class.getDeclaredMethods()) {
            if (!java.lang.reflect.Modifier.isPublic(method.getModifiers())) {
                continue;
            }
            assertThat(method.getReturnType())
                    .as("凭据元信息的访问器不得返回凭据内容类型")
                    .isNotEqualTo(char[].class);
            assertThat(method.getReturnType())
                    .as("凭据元信息的访问器不得返回 byte[]")
                    .isNotEqualTo(byte[].class);
        }
        assertThat(java.util.Arrays.stream(CredentialMetadata.class.getRecordComponents())
                .map(java.lang.reflect.RecordComponent::getType)
                .toList())
                .as("凭据元信息不得有任何字节数组字段 —— 那才可能承载密文或明文")
                .doesNotContain(byte[].class, char[].class);
    }

    @Test
    @DisplayName("9.8 轮换后使用新值，旧凭据不再被使用")
    void rotationTakesEffectAndTheOldValueIsNoLongerUsed() {
        credentialService.store("model-key", PLAINTEXT, "model-key", "ops");
        String rotated = "sk-rotated-secret-value-9876543210";

        CredentialMetadata metadata = credentialService.rotate("model-key", rotated, "ops");

        assertThat(metadata.version()).isEqualTo(2L);
        assertThat(credentialService.resolve("model-key"))
                .as("轮换后取到的是新值")
                .get()
                .isEqualTo(rotated);
        assertThat(credentialService.resolve("model-key").orElseThrow())
                .as("旧凭据不再被使用")
                .doesNotContain(PLAINTEXT);
        Credential stored = credentialStore.find("model-key").orElseThrow();
        assertThat(stored.ciphertext()).isNotEqualTo(PLAINTEXT);
        assertThat(stored.ciphertext()).doesNotContain("super-secret");
    }

    @Test
    @DisplayName("9.8 每次加密使用不同的初始化向量")
    void eachEncryptionUsesAFreshInitializationVector() {
        AesGcmCredentialCipher cipher =
                new AesGcmCredentialCipher("k1", AesGcmCredentialCipher.generateKey());

        io.github.itaudio.agentplatform.spi.governance.CredentialCipher.EncryptedSecret first =
                cipher.encrypt(PLAINTEXT);
        io.github.itaudio.agentplatform.spi.governance.CredentialCipher.EncryptedSecret second =
                cipher.encrypt(PLAINTEXT);

        assertThat(first.iv()).as("IV 不得重复").isNotEqualTo(second.iv());
        assertThat(first.ciphertext())
                .as("同一明文的两次密文不同")
                .isNotEqualTo(second.ciphertext());
    }

    @Test
    @DisplayName("9.8 轮换不存在的凭据时明确失败")
    void rotatingAMissingCredentialFailsLoudly() {
        assertThatThrownBy(() -> credentialService.rotate("nope", "value", "ops"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("nope");
    }

    @Test
    @DisplayName("9.9 凭据变更写入审计，且审计中不含凭据明文")
    void credentialChangesAreAuditedWithoutPlaintext() {
        credentialService.store("model-key", PLAINTEXT, "model-key", "ops");
        credentialService.rotate("model-key", "sk-another-secret-abcdefghij", "ops");

        List<io.github.itaudio.agentplatform.spi.governance.AuditEvent> events =
                auditService.search("ops", "model-key", null, null, null);

        assertThat(events)
                .as("凭据变更被审计")
                .hasSize(2);
        for (var event : events) {
            assertThat(event.detail())
                    .as("审计记录中不得含凭据明文")
                    .doesNotContain(PLAINTEXT)
                    .doesNotContain("super-secret")
                    .doesNotContain("another-secret");
        }
    }
}
