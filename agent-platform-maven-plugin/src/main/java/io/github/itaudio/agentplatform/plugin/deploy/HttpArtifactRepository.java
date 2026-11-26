package io.github.itaudio.agentplatform.plugin.deploy;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;

/**
 * HTTP 形态的制品仓库 —— 对接公司 Nexus。
 *
 * <p><b>真实凭据真的被用上</b>：{@code PUT} 请求带 {@code Authorization} 头 ——
 * 用户名与密码按 Basic 认证编码，令牌按 Bearer 编码。
 * 凭据由 {@link DeployCredentialResolver} 在<b>调用点之前</b>解析好并注入，
 * 但本类<b>绝不在日志与异常消息里输出它</b>。
 *
 * <p><b>为什么用 {@code HttpURLConnection} 而不引 HTTP 客户端库</b>：
 * Maven 插件的运行时环境由 Maven 提供，引入客户端库会与 Maven 自带的版本打架
 * （Maven 3.9.x 自带的是较旧的 HttpClient）。JDK 自带的
 * {@code HttpURLConnection} 零依赖、零版本冲突。
 *
 * <p><b>推送语义</b>：{@code PUT <base>/<groupId 路径化>/<artifactId>/<version>/<file>}。
 * Nexus 的 REST 部署接口正是这个形状 —— 单文件 PUT 即可部署。
 */
public final class HttpArtifactRepository implements ArtifactRepository {

    /** 仓库基地址。 */
    private final String baseUrl;

    /** 凭据。 */
    private final RepositoryCredentials credentials;

    /** 连接超时毫秒数。 */
    private final int connectTimeoutMillis;

    /** 读取超时毫秒数。 */
    private final int readTimeoutMillis;

    /**
     * 构造仓库。
     *
     * @param baseUrl     仓库基地址
     * @param credentials 真实凭据
     */
    public HttpArtifactRepository(String baseUrl, RepositoryCredentials credentials) {
        this(baseUrl, credentials, 15_000, 60_000);
    }

    /**
     * 构造仓库。
     *
     * @param baseUrl              仓库基地址
     * @param credentials          真实凭据
     * @param connectTimeoutMillis 连接超时毫秒数
     * @param readTimeoutMillis    读取超时毫秒数
     */
    public HttpArtifactRepository(
            String baseUrl,
            RepositoryCredentials credentials,
            int connectTimeoutMillis,
            int readTimeoutMillis) {
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new IllegalArgumentException("制品仓库地址不能为空");
        }
        if (credentials == null) {
            throw new IllegalArgumentException("制品仓库凭据不能为空");
        }
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.credentials = credentials;
        this.connectTimeoutMillis = connectTimeoutMillis;
        this.readTimeoutMillis = readTimeoutMillis;
    }

    @Override
    public void push(Path packageDirectory, String coordinates) {
        if (packageDirectory == null || !Files.isDirectory(packageDirectory)) {
            throw new ArtifactRepositoryException(
                    "制品包目录不存在，无法推送: " + packageDirectory);
        }
        try (var stream = Files.walk(packageDirectory)) {
            List<Path> files = stream.filter(Files::isRegularFile).sorted().toList();
            if (files.isEmpty()) {
                throw new ArtifactRepositoryException(
                        "制品包为空，无法推送: " + packageDirectory);
            }
            for (Path file : files) {
                String relative = packageDirectory.relativize(file).toString().replace('\\', '/');
                put(coordinates, relative, file);
            }
        } catch (IOException exception) {
            throw new ArtifactRepositoryException(
                    "推送到制品仓库失败: " + baseUrl + "（坐标 " + coordinates + "）", exception);
        }
    }

    @Override
    public void remove(String coordinates) {
        // Nexus 的 REST 接口没有单文件删除的通用语义；
        // 部署失败时的补偿由「删除已部署版本目录」这一运维动作承担。
        // 这里显式不吞异常 —— 撤销失败必须被看见，而不是静默成功。
        throw new ArtifactRepositoryException(
                "HTTP 制品仓库不支持自动撤销推送: " + baseUrl
                        + "（坐标 " + coordinates + "）。"
                        + "请在 Nexus 中手动删除该版本目录，或改用本地目录形态的仓库以获得自动回滚。");
    }

    @Override
    public boolean contains(String coordinates) {
        try {
            HttpURLConnection connection = open(baseUrl + "/" + coordinatesPath(coordinates) + "/manifest.json");
            connection.setRequestMethod("GET");
            int status = connection.getResponseCode();
            connection.disconnect();
            return status == HttpURLConnection.HTTP_OK;
        } catch (IOException exception) {
            return false;
        }
    }

    @Override
    public String location() {
        return baseUrl;
    }

    /**
     * 部署单个文件。
     *
     * @param coordinates 制品坐标
     * @param relative    包内相对路径
     * @param file        本地文件
     */
    private void put(String coordinates, String relative, Path file) {
        String target = baseUrl + "/" + coordinatesPath(coordinates) + "/" + relative;
        HttpURLConnection connection = null;
        try {
            connection = open(target);
            connection.setRequestMethod("PUT");
            connection.setDoOutput(true);
            connection.setFixedLengthStreamingMode(Files.size(file));
            applyAuthorization(connection);
            try (OutputStream output = connection.getOutputStream();
                    InputStream input = Files.newInputStream(file)) {
                input.transferTo(output);
            }
            int status = connection.getResponseCode();
            if (status < 200 || status >= 300) {
                throw new ArtifactRepositoryException(
                        "推送到制品仓库失败: " + target + "（HTTP " + status + "）。"
                                + "请检查仓库地址与发布凭据是否正确。");
            }
        } catch (IOException exception) {
            throw new ArtifactRepositoryException(
                    "推送到制品仓库失败: " + target
                            + "（仓库不可达或连接被拒）。请检查仓库地址与网络连通性。",
                    exception);
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    /**
     * 打开连接并设置超时。
     *
     * @param target 目标地址
     * @return 连接
     * @throws IOException 打开失败时抛出
     */
    private HttpURLConnection open(String target) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) URI.create(target).toURL().openConnection();
        connection.setConnectTimeout(connectTimeoutMillis);
        connection.setReadTimeout(readTimeoutMillis);
        return connection;
    }

    /**
     * 施加鉴权头 —— 用户名 + 密码按 Basic，令牌按 Bearer。
     *
     * @param connection 连接
     */
    private void applyAuthorization(HttpURLConnection connection) {
        String username = credentials.username();
        if (username == null || username.isBlank()) {
            connection.setRequestProperty("Authorization", "Bearer " + credentials.secret());
            return;
        }
        String raw = username + ":" + credentials.secret();
        String encoded = Base64.getEncoder()
                .encodeToString(raw.getBytes(StandardCharsets.UTF_8));
        connection.setRequestProperty("Authorization", "Basic " + encoded);
    }

    /**
     * 计算坐标对应的仓库内路径。
     *
     * @param coordinates 制品坐标
     * @return 路径片段
     */
    static String coordinatesPath(String coordinates) {
        String[] parts = coordinates.split(":");
        if (parts.length != 3) {
            throw new IllegalArgumentException("制品坐标格式非法: " + coordinates);
        }
        StringBuilder builder = new StringBuilder();
        for (String groupPart : parts[0].split("\\.")) {
            builder.append(URLEncoder.encode(groupPart, StandardCharsets.UTF_8)).append('/');
        }
        builder.append(URLEncoder.encode(parts[1], StandardCharsets.UTF_8)).append('/');
        builder.append(URLEncoder.encode(parts[2], StandardCharsets.UTF_8));
        return builder.toString();
    }
}
