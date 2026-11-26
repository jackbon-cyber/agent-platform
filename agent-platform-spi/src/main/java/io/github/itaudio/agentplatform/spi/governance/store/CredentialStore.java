package io.github.itaudio.agentplatform.spi.governance.store;

import io.github.itaudio.agentplatform.spi.governance.Credential;
import io.github.itaudio.agentplatform.spi.governance.CredentialMetadata;
import java.util.List;
import java.util.Optional;

/**
 * 凭据存储 SPI —— <b>加密与脱敏在这一层发生</b>。
 *
 * <p><b>方法签名不含租户参数</b>：租户过滤由实现方按当前上下文强制注入。
 *
 * <p><b>为什么明文不进入本接口的写入签名</b>：
 * 若 {@code save(String plaintext)} 直接收明文，明文就流经了调用栈 ——
 * 它可能出现在异常消息、堆栈、日志或调试器里。
 * 因此本接口只接收<b>已加密</b>的凭据实体：
 * 加密发生在更靠近调用方的一层（凭据服务），
 * 而<b>租户隔离与密文形态</b>由本层保证。
 *
 * <p><b>取用明文的通道是刻意分开的</b>：
 * {@link #decrypt} 是唯一能拿到明文的入口，
 * 它的返回值不落任何实体、不进任何日志、不进任何审计。
 */
public interface CredentialStore {

    /**
     * 保存一个已加密的凭据。
     *
     * @param credential 凭据实体（承载密文）
     * @return 被覆盖掉的旧凭据；无覆盖时为空
     */
    Optional<Credential> save(Credential credential);

    /**
     * 按名称查询凭据实体（含密文）。
     *
     * <p>返回<b>实体</b>而非明文 —— 调用方若要明文须显式走 {@link #decrypt}。
     *
     * @param name 凭据名称
     * @return 当前租户下的凭据实体；不存在或属其它租户时为空
     */
    Optional<Credential> find(String name);

    /**
     * 按名称查询凭据的<b>元信息</b>（不含密文，也不含明文）。
     *
     * @param name 凭据名称
     * @return 凭据元信息；不存在时为空
     */
    Optional<CredentialMetadata> findMetadata(String name);

    /**
     * 列出当前租户下的全部凭据元信息。
     *
     * @return 凭据元信息列表
     */
    List<CredentialMetadata> listMetadata();

    /**
     * 解密取用凭据明文。
     *
     * <p><b>这是平台内唯一能产出凭据明文的入口。</b>
     * 调用方负责在拿到明文后<b>立即</b>用于调用，
     * 不得写入任何可观测数据。
     *
     * @param name 凭据名称
     * @return 凭据明文；不存在时为空
     */
    Optional<String> decrypt(String name);
}
