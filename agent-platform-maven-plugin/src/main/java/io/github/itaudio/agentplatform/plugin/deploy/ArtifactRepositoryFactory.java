package io.github.itaudio.agentplatform.plugin.deploy;

import java.net.URI;
import java.nio.file.Path;
import java.util.function.Supplier;

/**
 * 制品仓库工厂 —— 按配置契约里的仓库地址选择实现。
 *
 * <p><b>支持三种形态</b>：
 * <ul>
 *   <li><b>本地目录</b>（{@code /path/to/repo} 或 Windows 盘符路径）—— 本地开发与构建机内网仓库；</li>
 *   <li><b>{@code file://}</b> —— 与本地目录同实现，只是写法不同；</li>
 *   <li><b>{@code http(s)://}</b> —— HTTP Nexus。</li>
 * </ul>
 *
 * <p><b>为什么「选哪种实现」要在一个地方决定</b>：
 * 若 Mojo 里出现 {@code if (url.startsWith("http"))} 这样的分支，
 * 就会有人后来加第四种形态时再加一个分支。
 * 工厂把「形态 → 实现」收敛成一张表，新增形态只加一行。
 */
public final class ArtifactRepositoryFactory {

    /** HTTP 形态的仓库实现来源 —— 由调用方按需提供（凭据在此处才被解析）。 */
    private final Supplier<HttpArtifactRepository> httpRepositorySource;

    /**
     * 构造工厂。
     *
     * <p><b>为什么是 {@link Supplier} 而不是已构造好的实例</b>：
     * HTTP 形态的仓库在构造时就需要凭据，而凭据只对 HTTP 形态才有意义。
     * 若这里收一个已构造好的实例，调用方就不得不<b>先</b>解析凭据 ——
     * 于是「推到本地目录仓库」也被迫要求一份用不上的凭据。
     * 交给工厂一个「需要时才产出」的来源，形态选择与凭据解析就解耦了。
     *
     * @param httpRepositorySource HTTP 形态的仓库实现来源
     */
    public ArtifactRepositoryFactory(Supplier<HttpArtifactRepository> httpRepositorySource) {
        if (httpRepositorySource == null) {
            throw new IllegalArgumentException("HTTP 形态的仓库实现来源不能为空");
        }
        this.httpRepositorySource = httpRepositorySource;
    }

    /**
     * 按地址创建制品仓库。
     *
     * @param repositoryUrl 仓库地址
     * @return 制品仓库
     * @throws ArtifactRepositoryException 地址为空或形态不支持时抛出
     */
    public ArtifactRepository create(String repositoryUrl) {
        if (repositoryUrl == null || repositoryUrl.isBlank()) {
            throw new ArtifactRepository.ArtifactRepositoryException(
                    "未配置制品仓库地址，无法推送制品。"
                            + "请在 agent-platform-config.json 的 nexus 段填写 url"
                            + "（或 snapshotUrl）。");
        }
        String trimmed = repositoryUrl.trim();

        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            return httpRepositorySource.get();
        }

        if (trimmed.startsWith("file://")) {
            // <b>为什么不用 URI.parse</b>：Windows 上常见的写法
            // {@code file://C:\path\to\repo} 里的盘符带反斜杠，
            // 不是合法的 URI —— {@code URI.create} 会抛
            // 「Illegal character in authority at index 9」。
            // 而 {@code file:///C:/path} （三斜杠、正斜杠）才是标准形态。
            // 两种写法都要能用，故先剥前缀，再按路径处理；
            // 标准形态下剥出来的正好是 {@code /C:/path}，
            // 去掉开头的斜杠即可还原成 Windows 路径。
            String remainder = trimmed.substring("file://".length());
            if (remainder.isBlank()) {
                throw new ArtifactRepository.ArtifactRepositoryException(
                        "file:// 形态的制品仓库地址缺少路径: " + repositoryUrl);
            }
            // 标准形态 file:///C:/x → 剥得 /C:/x → 去掉首斜杠 → C:/x
            // Windows 形态 file://C:\x → 剥得 C:\x → 不动
            if (remainder.startsWith("/") && remainder.length() > 1
                    && remainder.charAt(1) == ':') {
                remainder = remainder.substring(1);
            }
            return new LocalDirectoryArtifactRepository(Path.of(remainder));
        }

        if (trimmed.startsWith("ftp://")) {
            throw new ArtifactRepository.ArtifactRepositoryException(
                    "不支持的制品仓库形态: " + repositoryUrl
                            + "（当前支持本地目录、file:// 与 http(s)://）。");
        }

        return new LocalDirectoryArtifactRepository(Path.of(trimmed));
    }
}
