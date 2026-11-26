package io.github.itaudio.agentplatform.plugin.deploy;

import java.util.Objects;

/**
 * 发布凭据 —— 制品仓库与平台鉴权所用的<b>真实凭据值</b>。
 *
 * <p><b>凭据绝不进制品包</b>：本对象只在构建进程的内存里活一次，
 * 既不写入描述清单，也不写入日志与异常消息。
 * 守护见 {@code DeployCredentialGuardTest}。
 *
 * <p><b>为什么用不可变容器而不是裸字符串</b>：
 * 裸字符串在日志里很容易被顺手打印出来（"user=" + username + "&password=" + password）。
 * 本类的 {@link #toString()} 只输出<b>来源与主体</b>，不输出任何密钥内容 ——
 * 于是「不小心打了整个对象」也不会泄露。
 *
 * <p><b>凭据的来源</b>只有两处：环境变量、本地构建配置的 server 配置。
 * 两者都拿不到时<b>必须报错</b>，绝不静默用空凭据 ——
 * 空凭据推送到仓库会得到一个「看起来成功其实没权限」的假象。
 *
 * @param source   凭据来源标识（用于日志与诊断）
 * @param username 用户名；可为空（仅令牌型凭据）
 * @param secret   密钥或令牌；不可为空
 */
public final class RepositoryCredentials {

    /** 凭据来源：环境变量。 */
    public static final String SOURCE_ENVIRONMENT = "environment";

    /** 凭据来源：本地构建配置的 server 配置。 */
    public static final String SOURCE_MAVEN_SETTINGS = "maven-settings";

    /** 来源标识。 */
    private final String source;

    /** 用户名；可为空。 */
    private final String username;

    /** 密钥。 */
    private final String secret;

    /**
     * 构造凭据。
     *
     * @param source   来源标识
     * @param username 用户名；可为空
     * @param secret   密钥；不可为空白
     * @throws IllegalArgumentException 密钥缺失时抛出
     */
    public RepositoryCredentials(String source, String username, String secret) {
        if (source == null || source.isBlank()) {
            throw new IllegalArgumentException("凭据来源标识不能为空");
        }
        if (secret == null || secret.isBlank()) {
            throw new IllegalArgumentException("凭据密钥不能为空");
        }
        this.source = source;
        this.username = username;
        this.secret = secret;
    }

    /**
     * 返回凭据来源标识。
     *
     * @return 来源标识
     */
    public String source() {
        return source;
    }

    /**
     * 返回用户名。
     *
     * @return 用户名；无用户名时返回 {@code null}
     */
    public String username() {
        return username;
    }

    /**
     * 返回密钥。
     *
     * <p><b>该方法只供真正发起鉴权请求的代码调用</b>，
     * 任何日志、异常消息与制品内容都不得取用它的返回值。
     *
     * @return 密钥
     */
    public String secret() {
        return secret;
    }

    /**
     * 返回脱敏后的凭据描述 —— 可安全写入日志。
     *
     * @return 形如 {@code environment(AGENT_PLATFORM_TOKEN, 用户名未提供)} 的描述
     */
    public String describe() {
        return source + "(" + (username == null || username.isBlank() ? "用户名未提供" : username) + ")";
    }

    /**
     * 返回可安全写入日志的描述。
     *
     * <p><b>刻意不包含密钥</b> —— 这是「凭据不出现在日志」这条要求的兜底。
     *
     * @return 脱敏描述
     */
    @Override
    public String toString() {
        return describe();
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof RepositoryCredentials that)) {
            return false;
        }
        return Objects.equals(source, that.source)
                && Objects.equals(username, that.username)
                && Objects.equals(secret, that.secret);
    }

    @Override
    public int hashCode() {
        return Objects.hash(source, username, secret);
    }
}
