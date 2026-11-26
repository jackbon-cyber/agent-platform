package io.github.itaudio.agentplatform.spi.governance;

/**
 * 凭据加密器 —— 凭据密文化的<b>唯一实现入口</b>。
 *
 * <p>本期默认实现使用 JDK 自带的 AES/GCM（无第三方加密库依赖）。
 *
 * <p><b>接口不暴露明文以外的可观测数据</b>：
 * {@link #encrypt} 返回密文三元组（密文 / IV / 密钥标识），
 * 这些都可以安全落库与落日志；
 * 明文只在 {@link #decrypt} 的返回值中出现一次。
 */
public interface CredentialCipher {

    /**
     * 加密一段凭据明文。
     *
     * @param plaintext 凭据明文
     * @return 密文三元组
     */
    EncryptedSecret encrypt(String plaintext);

    /**
     * 解密一段密文。
     *
     * @param encrypted 密文三元组
     * @return 凭据明文
     */
    String decrypt(EncryptedSecret encrypted);

    /**
     * 返回当前使用的密钥标识。
     *
     * @return 密钥标识
     */
    String keyId();

    /**
     * 密文三元组 —— 密文、初始化向量与密钥标识。
     *
     * @param ciphertext 密文（Base64 编码）
     * @param iv         初始化向量（Base64 编码）
     * @param keyId      密钥标识
     */
    record EncryptedSecret(String ciphertext, String iv, String keyId) {

        /**
         * 构造并校验密文三元组。
         *
         * @throws IllegalArgumentException 缺项时抛出
         */
        public EncryptedSecret {
            if (ciphertext == null || ciphertext.isBlank()) {
                throw new IllegalArgumentException("密文不能为空");
            }
            if (iv == null || iv.isBlank()) {
                throw new IllegalArgumentException("初始化向量不能为空");
            }
            if (keyId == null || keyId.isBlank()) {
                throw new IllegalArgumentException("密钥标识不能为空");
            }
        }
    }
}
