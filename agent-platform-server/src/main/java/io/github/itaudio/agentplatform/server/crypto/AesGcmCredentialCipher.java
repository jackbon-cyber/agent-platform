package io.github.itaudio.agentplatform.server.crypto;

import io.github.itaudio.agentplatform.spi.governance.CredentialCipher;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * JDK 自带的 AES/GCM 凭据加密器 —— 本期默认的 {@link CredentialCipher} 实现。
 *
 * <p><b>为什么用 GCM 而不是 CBC</b>：GCM 是带认证的加密 ——
 * 密文被篡改时解密会失败，而不是产出垃圾明文。
 * 凭据被篡改后产出一段乱码明文，比直接报错危险得多。
 *
 * <p><b>不引入第三方加密库</b>：JDK 自带的 JCE 足以胜任，
 * 而加密库一旦引入就要考虑它的后端兼容性与供应链风险。
 *
 * <p><b>每次加密使用新的随机 IV</b>：GCM 要求 IV 不得重复 ——
 * 复用 IV 会让密钥流泄露，进而可恢复明文。
 * 因此本实现每次加密都从 {@link SecureRandom} 取新的 12 字节 IV。
 *
 * <p><b>密钥标识</b>：密钥标识随密文一起存储 ——
 * 密钥轮换后旧密文仍带着旧的标识，不会被误用新密钥解开。
 */
public final class AesGcmCredentialCipher implements CredentialCipher {

    /** 算法名。 */
    private static final String ALGORITHM = "AES";

    /** 变换名。 */
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";

    /** 密钥字节长度（AES-256）。 */
    private static final int KEY_LENGTH_BITS = 256;

    /** GCM 初始化向量字节长度（标准推荐 12 字节）。 */
    private static final int IV_LENGTH_BYTES = 12;

    /** GCM 认证标签字节长度。 */
    private static final int TAG_LENGTH_BITS = 128;

    /** 密钥标识。 */
    private final String keyId;

    /** 加密密钥。 */
    private final SecretKey secretKey;

    /** 随机源。 */
    private final SecureRandom random = new SecureRandom();

    /**
     * 用指定密钥构造加密器。
     *
     * @param keyId      密钥标识
     * @param secretKey  密钥
     */
    public AesGcmCredentialCipher(String keyId, SecretKey secretKey) {
        if (keyId == null || keyId.isBlank()) {
            throw new IllegalArgumentException("密钥标识不能为空");
        }
        if (secretKey == null) {
            throw new IllegalArgumentException("加密密钥不能为空");
        }
        this.keyId = keyId;
        this.secretKey = secretKey;
    }

    /**
     * 用给定密钥材料构造加密器。
     *
     * @param keyId     密钥标识
     * @param keyBytes  密钥字节（长度须为 16 / 24 / 32 字节）
     */
    public AesGcmCredentialCipher(String keyId, byte[] keyBytes) {
        this(keyId, toSecretKey(keyBytes));
    }

    /**
     * 生成一个新的随机密钥。
     *
     * @return AES-256 密钥
     */
    public static SecretKey generateKey() {
        try {
            KeyGenerator generator = KeyGenerator.getInstance(ALGORITHM);
            generator.init(KEY_LENGTH_BITS);
            return generator.generateKey();
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new IllegalStateException("当前 JDK 不支持 AES 密钥生成", exception);
        }
    }

    @Override
    public EncryptedSecret encrypt(String plaintext) {
        if (plaintext == null) {
            throw new IllegalArgumentException("凭据明文不能为空");
        }
        byte[] iv = new byte[IV_LENGTH_BYTES];
        random.nextBytes(iv);
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, secretKey, new GCMParameterSpec(TAG_LENGTH_BITS, iv));
            byte[] ciphertext = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            Base64.Encoder encoder = Base64.getEncoder();
            return new EncryptedSecret(
                    encoder.encodeToString(ciphertext), encoder.encodeToString(iv), keyId);
        } catch (java.security.GeneralSecurityException exception) {
            throw new IllegalStateException("凭据加密失败", exception);
        }
    }

    @Override
    public String decrypt(EncryptedSecret encrypted) {
        if (encrypted == null) {
            throw new IllegalArgumentException("密文不能为空");
        }
        Base64.Decoder decoder = Base64.getDecoder();
        try {
            byte[] ciphertext = decoder.decode(encrypted.ciphertext());
            byte[] iv = decoder.decode(encrypted.iv());
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, secretKey, new GCMParameterSpec(TAG_LENGTH_BITS, iv));
            return new String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8);
        } catch (java.security.GeneralSecurityException | IllegalArgumentException exception) {
            throw new IllegalStateException("凭据解密失败", exception);
        }
    }

    @Override
    public String keyId() {
        return keyId;
    }

    /**
     * 把密钥字节包装为密钥对象。
     *
     * @param keyBytes 密钥字节
     * @return 密钥对象
     */
    private static SecretKey toSecretKey(byte[] keyBytes) {
        if (keyBytes == null) {
            throw new IllegalArgumentException("密钥字节不能为空");
        }
        if (keyBytes.length != 16 && keyBytes.length != 24 && keyBytes.length != 32) {
            throw new IllegalArgumentException("AES 密钥长度必须为 16 / 24 / 32 字节: " + keyBytes.length);
        }
        return new SecretKeySpec(keyBytes, ALGORITHM);
    }
}
