package io.github.itaudio.agentplatform.spi.governance;

import java.time.Instant;

/**
 * 凭据元信息 —— 凭据对外可见的<b>唯一形态</b>。
 *
 * <p><b>为什么单独一个类型</b>：如果查询接口返回 {@link Credential}，
 * 调用方就拿到了密文与 IV —— 密文虽非明文，但把它暴露给无解密权限的调用方
 * 仍是信息泄露面。更重要的是，返回类型若能拿到密文，就<b>可能</b>顺带拿到明文
 * （取决于将来是否有人加一个 {@code plaintext()} 访问器）。
 *
 * <p>本类型<b>没有任何</b>承载凭据内容的字段 ——
 * 密文、明文、IV、密钥标识一概没有。
 * 「查询不返回明文」因此是<b>类型层面的事实</b>，而不是靠自觉遵守的约定。
 *
 * @param tenantId  租户标识
 * @param name      凭据名称
 * @param type      凭据类型
 * @param version   凭据版本号
 * @param rotatedAt 最近一次轮换时刻
 * @param createdAt 创建时刻
 */
public record CredentialMetadata(
        String tenantId,
        String name,
        String type,
        long version,
        Instant rotatedAt,
        Instant createdAt) {
}
