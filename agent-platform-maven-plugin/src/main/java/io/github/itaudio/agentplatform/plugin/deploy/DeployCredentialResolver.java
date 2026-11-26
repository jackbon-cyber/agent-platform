package io.github.itaudio.agentplatform.plugin.deploy;

import java.util.Optional;

/**
 * 发布凭据的<b>读取路径</b>（tasks.md 8.9）。
 *
 * <p><b>两个来源，优先级明确</b>：
 * <ol>
 *   <li><b>环境变量</b> —— 由配置契约里的<b>环境变量名</b>指向（{@code platform.tokenEnv}），
 *       或由 {@code nexus.serverId} 派生的约定变量名；</li>
 *   <li><b>本地构建配置的 server 配置</b> —— 即 {@code ~/.m2/settings.xml} 中
 *       {@code <server><id>serverId</id>} 对应的 {@code <username>} / {@code <password>}。</li>
 * </ol>
 *
 * <p><b>环境变量优先于 server 配置</b>：环境变量是「本次构建的显式覆盖」，
 * 而 server 配置是「构建机的持久默认值」。显式覆盖应当压过默认值。
 *
 * <p><b>两者都拿不到时必须报错</b>：不静默用空凭据。
 * 空凭据推到制品仓库会得到「看起来成功、其实没权限」的假象 ——
 * 错误离现场越远越贵。
 *
 * <p><b>凭据绝不进制品包</b>：本类只产出内存中的 {@link RepositoryCredentials}，
 * 不写任何文件。守护见 {@code DeployCredentialGuardTest}。
 *
 * <p><b>零 Maven 依赖</b>：server 配置的读取由 {@link MavenSettingsServerSource} 抽象，
 * 便于在测试中用真实 settings.xml 文件驱动。
 */
public final class DeployCredentialResolver {

    /** 环境变量中承载平台令牌时使用的默认变量名后缀。 */
    public static final String TOKEN_ENV_SUFFIX = "_TOKEN";

    /** 环境变量中承载仓库用户名时使用的后缀。 */
    public static final String USERNAME_ENV_SUFFIX = "_USERNAME";

    /** 环境变量中承载仓库密钥时使用的后缀。 */
    public static final String PASSWORD_ENV_SUFFIX = "_PASSWORD";

    /** server 配置来源。 */
    private final MavenSettingsServerSource settingsSource;

    /** 环境变量读取器（注入以便测试）。 */
    private final EnvironmentReader environmentReader;

    /**
     * 构造解析器 —— 使用真实的系统环境变量与默认的 settings 读取位置。
     */
    public DeployCredentialResolver() {
        this(MavenSettingsServerSource.defaultLocation(), System::getenv);
    }

    /**
     * 构造解析器。
     *
     * @param settingsSource   server 配置来源
     * @param environmentReader 环境变量读取器
     */
    public DeployCredentialResolver(
            MavenSettingsServerSource settingsSource,
            EnvironmentReader environmentReader) {
        this.settingsSource = settingsSource;
        this.environmentReader = environmentReader;
    }

    /**
     * 解析<b>制品仓库</b>的发布凭据。
     *
     * <p>环境变量名由 {@code serverId} 派生：{@code <SERVER_ID 规范化>_USERNAME} 与
     * {@code <SERVER_ID 规范化>_PASSWORD}。
     * 派生规则是<b>确定的</b>而非猜测 —— 错误消息里会列出实际查过的变量名。
     *
     * @param serverId {@code settings.xml} 中的 server 标识
     * @return 发布凭据
     * @throws DeployCredentialException 两个来源都拿不到凭据时抛出
     */
    public RepositoryCredentials resolveRepositoryCredentials(String serverId) {
        if (serverId == null || serverId.isBlank()) {
            throw new DeployCredentialException(
                    "未配置制品仓库的 serverId，无法读取发布凭据。"
                            + "请在 agent-platform-config.json 的 nexus 段填写 serverId，"
                            + "并在 ~/.m2/settings.xml 的 <server> 中配置同名条目，"
                            + "或用环境变量 " + serverId + "_USERNAME / " + serverId + "_PASSWORD 提供。");
        }
        String prefix = normalizeServerId(serverId);

        String usernameFromEnvironment = environmentReader.read(prefix + USERNAME_ENV_SUFFIX);
        String passwordFromEnvironment = environmentReader.read(prefix + PASSWORD_ENV_SUFFIX);
        if (passwordFromEnvironment != null && !passwordFromEnvironment.isBlank()) {
            return new RepositoryCredentials(
                    RepositoryCredentials.SOURCE_ENVIRONMENT,
                    usernameFromEnvironment,
                    passwordFromEnvironment);
        }

        Optional<MavenServerEntry> entry = settingsSource.find(serverId);
        if (entry.isPresent() && entry.get().password() != null && !entry.get().password().isBlank()) {
            return new RepositoryCredentials(
                    RepositoryCredentials.SOURCE_MAVEN_SETTINGS,
                    entry.get().username(),
                    entry.get().password());
        }

        throw new DeployCredentialException(
                "未找到制品仓库 " + serverId + " 的发布凭据。"
                        + "已查找: 环境变量 " + prefix + PASSWORD_ENV_SUFFIX
                        + "（用户名取自 " + prefix + USERNAME_ENV_SUFFIX + "），"
                        + "以及本地构建配置的 server 条目 " + serverId
                        + "（位置 " + settingsSource.location() + "）。"
                        + "请补齐其一；本 goal 不会以空凭据继续发布。");
    }

    /**
     * 解析<b>平台</b>的鉴权凭据。
     *
     * <p>平台令牌只从<b>环境变量</b>读取 —— 配置契约里的 {@code platform.tokenEnv}
     * 给出的就是<b>环境变量名</b>，不是令牌本身。
     * 平台不参与制品仓库的 server 配置体系，因此没有 server 配置这条退路。
     *
     * @param tokenEnv 环境变量名
     * @return 平台鉴权凭据
     * @throws DeployCredentialException 环境变量缺失或为空时抛出
     */
    public RepositoryCredentials resolvePlatformCredentials(String tokenEnv) {
        if (tokenEnv == null || tokenEnv.isBlank()) {
            throw new DeployCredentialException(
                    "未配置平台鉴权的环境变量名，无法读取平台凭据。"
                            + "请在 agent-platform-config.json 的 platform 段填写 tokenEnv。");
        }
        String token = environmentReader.read(tokenEnv);
        if (token == null || token.isBlank()) {
            throw new DeployCredentialException(
                    "平台鉴权环境变量 " + tokenEnv + " 未设置或为空，无法登记到平台注册中心。"
                            + "请先导出该环境变量；本 goal 不会以空凭据继续登记。");
        }
        return new RepositoryCredentials(
                RepositoryCredentials.SOURCE_ENVIRONMENT, null, token);
    }

    /**
     * 返回本次解析实际查过的环境变量名 —— 用于诊断。
     *
     * @param serverId server 标识
     * @return 环境变量名列表
     */
    public java.util.List<String> repositoryEnvironmentVariableNames(String serverId) {
        String prefix = normalizeServerId(serverId);
        return java.util.List.of(prefix + USERNAME_ENV_SUFFIX, prefix + PASSWORD_ENV_SUFFIX);
    }

    /**
     * 把 serverId 规范化为环境变量名前缀。
     *
     * <p>非字母数字字符统一替换为下划线并转大写 ——
     * {@code nexus-internal} → {@code NEXUS_INTERNAL}。
     *
     * @param serverId server 标识
     * @return 规范化前缀
     */
    static String normalizeServerId(String serverId) {
        if (serverId == null || serverId.isBlank()) {
            return "";
        }
        StringBuilder builder = new StringBuilder(serverId.length());
        for (char character : serverId.toCharArray()) {
            builder.append(Character.isLetterOrDigit(character) ? character : '_');
        }
        return builder.toString().toUpperCase(java.util.Locale.ROOT);
    }

    /**
     * 环境变量读取器 —— 抽成接口以便测试注入确定的值。
     */
    @FunctionalInterface
    public interface EnvironmentReader {

        /**
         * 读取一个环境变量。
         *
         * @param name 变量名
         * @return 变量值；未设置时返回 {@code null}
         */
        String read(String name);
    }

    /**
     * server 配置来源 —— 从本地构建配置读取 {@code <server>} 条目。
     */
    public interface MavenSettingsServerSource {

        /**
         * 查找某个 server 条目。
         *
         * @param serverId server 标识
         * @return 条目；不存在时返回空
         */
        Optional<MavenServerEntry> find(String serverId);

        /**
         * 返回该来源的位置描述 —— 用于错误消息。
         *
         * @return 位置描述
         */
        String location();

        /**
         * 返回默认位置（{@code ~/.m2/settings.xml}）的来源。
         *
         * @return 来源
         */
        static MavenSettingsServerSource defaultLocation() {
            return new FileMavenSettingsServerSource(MavenSettingsServerSource.defaultSettingsPath());
        }

        /**
         * 返回默认的 settings.xml 路径。
         *
         * @return 路径；无法确定时返回 {@code null}
         */
        static java.nio.file.Path defaultSettingsPath() {
            String home = System.getProperty("user.home");
            if (home == null || home.isBlank()) {
                return null;
            }
            return java.nio.file.Path.of(home, ".m2", "settings.xml");
        }
    }
}
