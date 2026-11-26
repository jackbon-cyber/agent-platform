package io.github.itaudio.agentplatform.runtime.store;

import io.github.itaudio.agentplatform.runtime.tenant.TenantFilter;
import io.github.itaudio.agentplatform.spi.governance.Credential;
import io.github.itaudio.agentplatform.spi.governance.CredentialCipher;
import io.github.itaudio.agentplatform.spi.governance.CredentialMetadata;
import io.github.itaudio.agentplatform.spi.governance.store.CredentialStore;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 进程内凭据存储 —— 本期默认的 {@link CredentialStore} 实现。
 *
 * <p><b>存储形态只有密文</b>：本类持有的 map 里
 * {@link Credential} 实体的密文字段永远是密文 ——
 * 明文从不在此驻留，明文只在 {@link #decrypt} 的返回值中出现一次。
 *
 * <p><b>租户过滤强制注入</b>：所有读操作按当前上下文过滤。
 */
public final class InMemoryCredentialStore implements CredentialStore {

    /** 租户过滤守卫。 */
    private final TenantFilter tenantFilter;

    /** 加解密器。 */
    private final CredentialCipher cipher;

    /** 「租户|名称」 → 凭据实体（含密文）。 */
    private final Map<String, Credential> credentials = new LinkedHashMap<>();

    /**
     * 构造存储。
     *
     * @param tenantFilter 租户过滤守卫
     * @param cipher       加解密器
     */
    public InMemoryCredentialStore(TenantFilter tenantFilter, CredentialCipher cipher) {
        this.tenantFilter = tenantFilter;
        this.cipher = cipher;
    }

    @Override
    public synchronized Optional<Credential> save(Credential credential) {
        String tenantId = tenantFilter.currentTenant();
        Credential scoped = new Credential(
                tenantId, credential.name(), credential.type(), credential.ciphertext(),
                credential.iv(), credential.keyId(), credential.version(),
                credential.rotatedAt(), credential.createdAt());
        return Optional.ofNullable(
                credentials.put(key(tenantId, scoped.name()), scoped));
    }

    @Override
    public synchronized Optional<Credential> find(String name) {
        if (name == null || name.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(credentials.get(key(tenantFilter.currentTenant(), name)));
    }

    @Override
    public synchronized Optional<CredentialMetadata> findMetadata(String name) {
        return find(name).map(Credential::metadata);
    }

    @Override
    public synchronized List<CredentialMetadata> listMetadata() {
        String tenantId = tenantFilter.currentTenant();
        List<CredentialMetadata> result = new ArrayList<>();
        for (Credential credential : credentials.values()) {
            if (tenantId.equals(credential.tenantId())) {
                result.add(credential.metadata());
            }
        }
        return List.copyOf(result);
    }

    @Override
    public synchronized Optional<String> decrypt(String name) {
        Optional<Credential> credential = find(name);
        if (credential.isEmpty()) {
            return Optional.empty();
        }
        Credential value = credential.get();
        return Optional.of(cipher.decrypt(new CredentialCipher.EncryptedSecret(
                value.ciphertext(), value.iv(), value.keyId())));
    }

    /**
     * 构造唯一键。
     *
     * @param tenantId 租户标识
     * @param name     凭据名称
     * @return 唯一键
     */
    private static String key(String tenantId, String name) {
        return tenantId + "|" + name;
    }
}
