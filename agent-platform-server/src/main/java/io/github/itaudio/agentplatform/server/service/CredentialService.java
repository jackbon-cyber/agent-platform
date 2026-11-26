package io.github.itaudio.agentplatform.server.service;

import io.github.itaudio.agentplatform.server.crypto.CredentialLeakGuard;
import io.github.itaudio.agentplatform.runtime.tenant.TenantFilter;
import io.github.itaudio.agentplatform.spi.governance.AuditAction;
import io.github.itaudio.agentplatform.spi.governance.AuditResult;
import io.github.itaudio.agentplatform.spi.governance.Credential;
import io.github.itaudio.agentplatform.spi.governance.CredentialCipher;
import io.github.itaudio.agentplatform.spi.governance.CredentialMetadata;
import io.github.itaudio.agentplatform.spi.governance.store.CredentialStore;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * 凭据托管服务 —— 登记、查询与轮换凭据。
 *
 * <p><b>明文的生命周期</b>：明文只在本方法的<b>参数</b>与
 * {@link #resolve} 的<b>返回值</b>中出现。
 * 写入存储时它已被加密为密文；查询时只返回 {@link CredentialMetadata}，
 * 该类型<b>在结构上就没有</b>承载明文的字段。
 *
 * <p><b>轮换后使用新值</b>：轮换会用新明文重新加密并替换旧密文，
 * 版本号递增 —— 此后 {@link #resolve} 拿到的是新值，
 * 旧凭据不再被使用。
 *
 * <p><b>审计不含明文</b>：审计只记凭据<b>名称</b>与类型，
 * 细节描述经 {@link CredentialLeakGuard} 脱敏后才入库。
 */
public final class CredentialService {

    /** 凭据存储。 */
    private final CredentialStore credentialStore;

    /** 加解密器。 */
    private final CredentialCipher cipher;

    /** 租户过滤守卫。 */
    private final TenantFilter tenantFilter;

    /** 审计服务。 */
    private final AuditService auditService;

    /** 时钟。 */
    private final Clock clock;

    /**
     * 构造凭据服务。
     *
     * @param credentialStore 凭据存储
     * @param cipher          加解密器
     * @param tenantFilter    租户过滤守卫
     * @param auditService    审计服务
     * @param clock           时钟
     */
    public CredentialService(
            CredentialStore credentialStore,
            CredentialCipher cipher,
            TenantFilter tenantFilter,
            AuditService auditService,
            Clock clock) {
        this.credentialStore = credentialStore;
        this.cipher = cipher;
        this.tenantFilter = tenantFilter;
        this.auditService = auditService;
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    /**
     * 登记一个凭据。
     *
     * <p>存储形态为<b>密文</b>：明文在写入前已被加密。
     *
     * @param name      凭据名称
     * @param plaintext 凭据明文
     * @param type      凭据类型
     * @param actor     操作主体标识
     * @return 凭据元信息
     * @throws IllegalArgumentException 参数缺失时抛出
     */
    public CredentialMetadata store(String name, String plaintext, String type, String actor) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("凭据名称不能为空");
        }
        if (plaintext == null || plaintext.isEmpty()) {
            throw new IllegalArgumentException("凭据明文不能为空");
        }
        if (type == null || type.isBlank()) {
            throw new IllegalArgumentException("凭据类型不能为空");
        }
        Instant now = Instant.now(clock);
        CredentialCipher.EncryptedSecret encrypted = cipher.encrypt(plaintext);
        credentialStore.save(new Credential(
                tenantFilter.currentTenant(), name, type, encrypted.ciphertext(), encrypted.iv(),
                encrypted.keyId(), 1L, now, now));
        auditService.record(actor, AuditAction.CREDENTIAL_CHANGED, name,
                AuditResult.SUCCESS, "登记凭据，类型 " + type);
        return credentialStore.findMetadata(name).orElseThrow();
    }

    /**
     * 查询凭据的元信息 —— <b>不含明文，也不含密文</b>。
     *
     * @param name 凭据名称
     * @return 凭据元信息；不存在时为空
     */
    public Optional<CredentialMetadata> metadata(String name) {
        return credentialStore.findMetadata(name);
    }

    /**
     * 列出全部凭据的元信息。
     *
     * @return 凭据元信息列表
     */
    public List<CredentialMetadata> listMetadata() {
        return credentialStore.listMetadata();
    }

    /**
     * 解密取用凭据明文。
     *
     * <p><b>调用方负责</b>：拿到明文后立即用于调用，
     * 不得写入任何可观测数据。
     *
     * @param name 凭据名称
     * @return 凭据明文；不存在时为空
     */
    public Optional<String> resolve(String name) {
        return credentialStore.decrypt(name);
    }

    /**
     * 轮换一个凭据。
     *
     * <p><b>轮换后旧凭据不再被使用</b>：新明文重新加密后替换旧密文，
     * 版本号递增；此后 {@link #resolve} 返回的是新值。
     *
     * @param name        凭据名称
     * @param newPlaintext 新的凭据明文
     * @param actor       操作主体标识
     * @return 轮换后的凭据元信息
     * @throws IllegalStateException 凭据不存在时抛出
     */
    public CredentialMetadata rotate(String name, String newPlaintext, String actor) {
        if (newPlaintext == null || newPlaintext.isEmpty()) {
            throw new IllegalArgumentException("新的凭据明文不能为空");
        }
        Credential existing = credentialStore.find(name)
                .orElseThrow(() -> new IllegalStateException("凭据不存在: " + name));
        Instant now = Instant.now(clock);
        CredentialCipher.EncryptedSecret encrypted = cipher.encrypt(newPlaintext);
        credentialStore.save(new Credential(
                existing.tenantId(), existing.name(), existing.type(),
                encrypted.ciphertext(), encrypted.iv(), encrypted.keyId(),
                existing.version() + 1, now, existing.createdAt()));
        auditService.record(actor, AuditAction.CREDENTIAL_CHANGED, name,
                AuditResult.SUCCESS, "轮换凭据，版本 " + (existing.version() + 1));
        return credentialStore.findMetadata(name).orElseThrow();
    }
}
