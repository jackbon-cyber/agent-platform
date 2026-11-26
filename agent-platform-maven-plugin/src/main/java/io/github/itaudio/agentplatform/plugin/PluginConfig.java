package io.github.itaudio.agentplatform.plugin;

import io.github.itaudio.agentplatform.config.ScaffoldConfig;
import io.github.itaudio.agentplatform.config.ScaffoldConfigException;
import io.github.itaudio.agentplatform.config.ScaffoldConfigLoader;
import io.github.itaudio.agentplatform.config.ScaffoldConfigProjection;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

/**
 * 插件侧的配置定位与读取。
 *
 * <p><b>查找顺序</b>（先近后远）：
 * <ol>
 *   <li>从工程 pom 所在目录<b>向上</b>逐级查找 {@code agent-platform-config.json}；</li>
 *   <li>环境变量 {@code AGENT_PLATFORM_CONFIG} 指向的路径；</li>
 *   <li>用户主目录 {@code ~/.m2/agent-platform-config.json}。</li>
 * </ol>
 * 三处都找不到时抛<b>明确错误</b>并列出已查找的位置 ——
 * 「找不到配置」必须可诊断，不能默默用默认值。
 *
 * <p><b>凭据不在这里</b>：本类只承载配置<b>契约</b>的引用
 * （serverId、环境变量名），不含任何凭据值。
 * 发布用的凭据由 {@code settings.xml} 的 server 配置与环境变量提供。
 */
public final class PluginConfig {

    /** 配置文件名。 */
    public static final String CONFIG_FILE_NAME = "agent-platform-config.json";

    /** 环境变量名 —— 指向配置文件路径。 */
    public static final String CONFIG_PATH_ENV = "AGENT_PLATFORM_CONFIG";

    /** 配置契约。 */
    private final ScaffoldConfig config;

    /** 派生投影。 */
    private final ScaffoldConfigProjection projection;

    /** 配置文件的实际来源路径。 */
    private final Path source;

    /**
     * 构造插件配置。
     *
     * @param config 配置契约
     * @param source 配置文件来源路径
     */
    private PluginConfig(ScaffoldConfig config, Path source) {
        this.config = config;
        this.projection = new ScaffoldConfigProjection(config);
        this.source = source;
    }

    /**
     * 从指定文件读取配置。
     *
     * @param path 配置文件路径
     * @return 插件配置
     * @throws ScaffoldConfigException 文件不存在或格式非法时抛出
     */
    public static PluginConfig fromFile(Path path) {
        return new PluginConfig(ScaffoldConfigLoader.load(path), path.toAbsolutePath());
    }

    /**
     * 从工程 pom 所在目录出发定位并读取配置。
     *
     * @param pomDirectory 工程 pom 所在目录
     * @return 插件配置
     * @throws ScaffoldConfigException 找不到配置或配置非法时抛出
     */
    public static PluginConfig fromProject(Path pomDirectory) {
        List<Path> searched = new java.util.ArrayList<>();

        Optional<Path> found = searchUpwards(pomDirectory, searched);
        if (found.isPresent()) {
            return fromFile(found.get());
        }

        String fromEnvironment = System.getenv(CONFIG_PATH_ENV);
        if (fromEnvironment != null && !fromEnvironment.isBlank()) {
            Path path = Path.of(fromEnvironment);
            searched.add(path);
            if (Files.isRegularFile(path)) {
                return fromFile(path);
            }
        }

        Path home = userHome();
        if (home != null) {
            Path path = home.resolve(".m2").resolve(CONFIG_FILE_NAME);
            searched.add(path);
            if (Files.isRegularFile(path)) {
                return fromFile(path);
            }
        }

        throw new ScaffoldConfigException(
                "未找到 " + CONFIG_FILE_NAME + "。已查找: " + searched
                        + "。请运行配置向导产出该文件并放到工程根目录，"
                        + "或用环境变量 " + CONFIG_PATH_ENV + " 指定其路径。");
    }

    /**
     * 从目录向上逐级查找配置文件。
     *
     * @param startDirectory 起始目录
     * @param searched 已查找位置收集器（用于错误信息）
     * @return 命中的配置文件路径；未命中时返回空
     */
    private static Optional<Path> searchUpwards(Path startDirectory, List<Path> searched) {
        Path current = startDirectory == null ? null : startDirectory.toAbsolutePath();
        while (current != null) {
            Path candidate = current.resolve(CONFIG_FILE_NAME);
            searched.add(candidate);
            if (Files.isRegularFile(candidate)) {
                return Optional.of(candidate);
            }
            current = current.getParent();
        }
        return Optional.empty();
    }

    /**
     * 返回用户主目录。
     *
     * @return 主目录；无法确定时返回 {@code null}
     */
    private static Path userHome() {
        String home = System.getProperty("user.home");
        return home == null || home.isBlank() ? null : Path.of(home);
    }

    /**
     * 返回配置契约本体。
     *
     * @return 配置契约
     */
    public ScaffoldConfig config() {
        return config;
    }

    /**
     * 返回派生投影 —— 与 Archetype 用的是**同一个**投影层。
     *
     * @return 投影
     */
    public ScaffoldConfigProjection projection() {
        return projection;
    }

    /**
     * 返回配置文件的来源路径。
     *
     * @return 来源路径
     */
    public Path source() {
        return source;
    }
}
