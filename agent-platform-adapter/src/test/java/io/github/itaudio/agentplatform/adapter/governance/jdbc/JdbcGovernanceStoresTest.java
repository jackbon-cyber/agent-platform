// d:\myproject\agent-platform\agent-platform-adapter\src\test\java\io\github\itaudio\agentplatform\adapter\governance\jdbc\JdbcGovernanceStoresTest.java
package io.github.itaudio.agentplatform.adapter.governance.jdbc;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.spi.governance.CredentialCipher;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import io.github.itaudio.agentplatform.spi.governance.AuditAction;
import io.github.itaudio.agentplatform.spi.governance.AuditEvent;
import io.github.itaudio.agentplatform.spi.governance.AuditResult;
import io.github.itaudio.agentplatform.spi.governance.Credential;
import io.github.itaudio.agentplatform.spi.governance.CredentialCipher;
import io.github.itaudio.agentplatform.spi.governance.TenantResolver;
import java.sql.DriverManager;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** JDBC 治理存储测试（H2 真实 SQL）：审计追加/检索/租户隔离、凭据密文可解密。 */
class JdbcGovernanceStoresTest {

    /** 每用例独立 H2 库。 */
    private static String url() {
        return "jdbc:h2:mem:gdb" + System.nanoTime() + ";DB_CLOSE_DELAY=-1";
    }

    @Test
    @DisplayName("happy path：审计追加检索与租户隔离、凭据只存密文可解密")
    void auditAndCredentialJdbc() throws Exception {
        String url = url();
        AtomicReference<String> tenant = new AtomicReference<>("tenant-a");
        TenantResolver resolver = tenant::get;
        io.github.itaudio.agentplatform.adapter.memory.pgvector.PgVectorLongTermStore.ConnectionProvider provider =
                () -> DriverManager.getConnection(url, "sa", "");
        JdbcAuditEventStore audit = new JdbcAuditEventStore(provider, resolver);
        Instant now = Instant.now();
        audit.append(new AuditEvent("ignored", "actor-1", AuditAction.TOOL_INVOKED, "tool-a",
                AuditResult.SUCCESS, "ok", now));
        assertThat(audit.count()).isEqualTo(1);
        assertThat(audit.search("actor-1", null, null, null, null)).hasSize(1);
        tenant.set("tenant-b");
        assertThat(audit.count()).isZero();
        assertThat(audit.search(null, null, null, null, null)).isEmpty();
        tenant.set("tenant-a");

        TestCipher cipher = new TestCipher();
        JdbcCredentialStore credentials = new JdbcCredentialStore(provider, resolver, cipher);
        CredentialCipher.EncryptedSecret encrypted = cipher.encrypt("s3cr3t-value");
        Instant rotated = Instant.now();
        credentials.save(new Credential("tenant-a", "db-password", "integration",
                encrypted.ciphertext(), encrypted.iv(), encrypted.keyId(), 1L, rotated, rotated));
        assertThat(credentials.find("db-password")).get()
                .satisfies(c -> assertThat(c.ciphertext()).isNotEqualTo("s3cr3t-value"));
        assertThat(credentials.decrypt("db-password")).contains("s3cr3t-value");
        assertThat(credentials.findMetadata("db-password")).get()
                .satisfies(m -> assertThat(m.name()).isEqualTo("db-password"));
        tenant.set("tenant-b");
        assertThat(credentials.find("db-password")).isEmpty();
    }

    /** 测试用 AES/GCM 加解密器（adapter 不能反向依赖 server 的实现）。 */
    static final class TestCipher implements CredentialCipher {
        private final byte[] key = new byte[32];
        private final SecureRandom random = new SecureRandom();

        TestCipher() {
            random.nextBytes(key);
        }

        @Override
        public CredentialCipher.EncryptedSecret encrypt(String plaintext) {
            try {
                byte[] iv = new byte[12];
                random.nextBytes(iv);
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"),
                        new GCMParameterSpec(128, iv));
                return new CredentialCipher.EncryptedSecret(
                        Base64.getEncoder().encodeToString(
                                cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8))),
                        Base64.getEncoder().encodeToString(iv), "k1");
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }

        @Override
        public String decrypt(CredentialCipher.EncryptedSecret encrypted) {
            try {
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"),
                        new GCMParameterSpec(128, Base64.getDecoder().decode(encrypted.iv())));
                return new String(cipher.doFinal(Base64.getDecoder().decode(encrypted.ciphertext())),
                        StandardCharsets.UTF_8);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }

        @Override
        public String keyId() {
            return "k1";
        }
    }
}
