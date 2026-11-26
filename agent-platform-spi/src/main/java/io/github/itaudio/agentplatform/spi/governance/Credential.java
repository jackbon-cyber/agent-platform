package io.github.itaudio.agentplatform.spi.governance;

import java.time.Instant;

/**
 * 凭据实体 —— 平台托管的凭据的<b>存储形态</b>。
 *
 * <p><b>本类型只承载密文，绝不承载明文</b>：
 * 没有明文字段，也没有能返回明文的访问器 ——
 * 需要明文的运行期调用必须走 {@code CredentialStore} 的<b>解密取用</b>通道，
 * 那条通道的返回值不落任何实体、不入任何日志、不入任何审计。
 *
 * <p><b>密文三元组</b>：{@code ciphertext}（密文）/ {@code iv}（初始化向量）/
 * {@code keyId}（密钥标识）。三者缺一则无法解密 ——
 * 密钥标识让密钥轮换成为可能：换密钥后旧密文仍带着旧的 keyId，
 * 不会被误用新密钥解开。
 *
 * @param tenantId   租户标识
 * @param name       凭据名称（同一租户下唯一）
 * @param type       凭据类型（如 {@code model-key} / {@code integration} / {@code token}）
 * @param ciphertext 密文
 * @param iv         初始化向量
 * @param keyId      密钥标识
 * @param version    凭据版本号；每次轮换递增
 * @param rotatedAt  最近一次轮换时刻
 * @param createdAt  创建时刻
 */
public record Credential(
        String tenantId,
        String name,
        String type,
        String ciphertext,
        String iv,
        String keyId,
        long version,
        Instant rotatedAt,
        Instant createdAt) {

    /**
     * 构造并校验凭据实体。
     *
     * @param tenantId   租户标识
     * @param name       凭据名称
     * @param type       凭据类型
     * @param ciphertext 密文
     * @param iv         初始化向量
     * @param keyId      密钥标识
     * @param version    版本号
     * @param rotatedAt  轮换时刻
     * @param createdAt  创建时刻
     * @throws IllegalArgumentException 必填项缺失时抛出
     */
    public Credential {
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalArgumentException("租户标识不能为空");
        }
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("凭据名称不能为空");
        }
        if (type == null || type.isBlank()) {
            throw new IllegalArgumentException("凭据类型不能为空");
        }
        if (ciphertext == null || ciphertext.isBlank()) {
            throw new IllegalArgumentException("凭据密文不能为空");
        }
        if (iv == null || iv.isBlank()) {
            throw new IllegalArgumentException("凭据初始化向量不能为空");
        }
        if (keyId == null || keyId.isBlank()) {
            throw new IllegalArgumentException("凭据密钥标识不能为空");
        }
        if (version < 1) {
            throw new IllegalArgumentException("凭据版本号必须从 1 开始: " + version);
        }
        if (rotatedAt == null) {
            throw new IllegalArgumentException("凭据轮换时刻不能为空");
        }
        if (createdAt == null) {
            throw new IllegalArgumentException("凭据创建时刻不能为空");
        }
    }

    /**
     * 返回凭据的<b>元信息视图</b> —— 查询接口只返回它。
     *
     * <p>元信息视图不含密文，更不含明文 ——
     * 这是"查询凭据不返回明文"这条要求的结构性保证：
     * 业务方拿到的是 {@link CredentialMetadata} 类型，
     * 而它在类型层面就没有承载明文的字段。
     *
     * @return 凭据元信息
     */
    public CredentialMetadata metadata() {
        return new CredentialMetadata(tenantId, name, type, version, rotatedAt, createdAt);
    }
}
