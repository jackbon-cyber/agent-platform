package io.github.itaudio.agentplatform.plugin.deploy;

import java.nio.file.Path;

/**
 * 制品仓库 —— {@code agent:deploy} 的<b>推送目标</b>。
 *
 * <p><b>为什么抽成接口</b>：制品仓库有多种形态（本地目录 / {@code file://} / HTTP Nexus），
 * 而 deploy 的编排语义（先推后登、失败回滚）是<b>与形态无关</b>的。
 * 把「怎么推」抽出去，编排逻辑才能被独立测试 —— 不必真架一个 Nexus 就能验证
 * 「仓库不可达时发布失败、平台不出现半成品条目」。
 *
 * <p><b>推送必须可回滚</b>：{@link #push} 成功后必须能通过 {@link #remove} 撤销。
 * 这是「登记失败时平台与制品仓库都不留半成品」这条验收句的机制基础。
 *
 * <p><b>凭据不出现在签名里</b>：凭据在实现内部按需读取，
 * 不作为接口参数传递 —— 避免它出现在调用栈与日志里。
 */
public interface ArtifactRepository {

    /**
     * 把制品包推送到仓库。
     *
     * @param packageDirectory 制品包目录
     * @param coordinates      制品坐标（{@code groupId:artifactId:version}）
     * @throws ArtifactRepositoryException 仓库不可达或推送失败时抛出
     */
    void push(Path packageDirectory, String coordinates);

    /**
     * 撤销一次推送 —— 删除本次推送落地的内容。
     *
     * <p><b>必须是幂等的</b>：目标不存在时不得抛错 ——
     * 回滚路径本身可能已经失败过一次，再失败会掩盖原始错误。
     *
     * @param coordinates 制品坐标
     */
    void remove(String coordinates);

    /**
     * 判断某个坐标的制品是否存在于仓库中。
     *
     * @param coordinates 制品坐标
     * @return 是否存在
     */
    boolean contains(String coordinates);

    /**
     * 返回仓库地址的可读描述 —— 用于日志与错误消息。
     *
     * @return 地址描述
     */
    String location();

    /**
     * 判断本形态的仓库是否需要发布凭据。
     *
     * <p><b>为什么这是仓库自己的属性而不是调用方的分支</b>：
     * 「本地目录仓库不需要鉴权，HTTP Nexus 需要」是<b>形态的事实</b>，
     * 由仓库实现自己回答最准确。若让调用方按地址前缀判断，
     * 就会在 Mojo 里留下一条 {@code if (url.startsWith("http"))} ——
     * 那是「新增第四种形态时再加一个分支」的温床。
     *
     * <p><b>为什么这条性质值得被显式建模</b>：
     * 本地目录仓库<b>根本没有鉴权机制</b>。
     * 若对这类仓库也要求凭据，那么「把制品推到本机构建机上的共享目录」
     * —— 这是内网构建的常见形态 —— 会被一条与形态无关的凭据检查挡住。
     *
     * @return 是否需要发布凭据
     */
    default boolean requiresCredentials() {
        return true;
    }

    /**
     * 制品仓库不可达或推送失败时抛出。
     *
     * <p><b>消息里不含凭据</b>。
     */
    class ArtifactRepositoryException extends RuntimeException {

        private static final long serialVersionUID = 1L;

        /**
         * 构造异常。
         *
         * @param message 可安全写入日志的错误说明
         * @param cause   底层原因；可为 {@code null}
         */
        public ArtifactRepositoryException(String message, Throwable cause) {
            super(message, cause);
        }

        /**
         * 构造异常。
         *
         * @param message 可安全写入日志的错误说明
         */
        public ArtifactRepositoryException(String message) {
            super(message);
        }
    }
}
