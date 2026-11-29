package io.github.itaudio.agentplatform.adapter.loop.git;

import io.github.itaudio.agentplatform.spec.PortImplementationIds;
import io.github.itaudio.agentplatform.spi.loop.GitPlatformPort;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Map;

/**
 * Gitea 平台的闭环适配器 —— 本地验证用的实现。
 *
 * <p><b>为什么本地验证用 Gitea 而不用 GitLab</b>：
 * 本机总内存 7.9GB、可用仅 1.2GB，而 GitLab CE 的镜像体积与初始化内存需求
 * 都远超这个余量，其镜像 CDN 在本环境也出现 DNS 解析失败。
 * Gitea 的资源占用低一个数量级，能在本机跑起完整链路 ——
 * 而「本地跑不通」等于「端到端闭环无法验证」。
 *
 * <p><b>本实现不提供合并</b>：端口不提供该方法，实现也不提供 ——
 * 合并是人工闸门，见 ADR-0012。
 *
 * <p><b>端点与 GitLab 的差异</b>：
 * Gitea 用 Pull Request（而非 Merge Request），用 Actions（而非 Pipeline）。
 * 这些差异只体现在本类的方法里，契约层不可见。
 */
public final class GiteaAdapter implements GitPlatformPort {

    /** 实现标识 —— 装配期按此选定实现。 */
    public static final String IMPLEMENTATION_ID = PortImplementationIds.LOOP_GIT_PLATFORM_GITEA;

    /** 端口标识 —— Git 平台的可插拔边界标识。 */
    public static final String PORT_ID = GitPlatformPort.PORT_ID;

    /** 默认请求超时。 */
    private static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(30);

    /**
     * 共享支撑。
     */
    private final GitPlatformAdapterSupport support;

    /**
     * 仓库属主。
     */
    private final String owner;

    /**
     * 仓库名。
     */
    private final String repository;

    /**
     * 以默认超时构造适配器。
     *
     * @param baseUrl    Gitea 根地址；不可为空白
     * @param token      访问令牌；不可为空白
     * @param owner      仓库属主；不可为空白
     * @param repository 仓库名；不可为空白
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public GiteaAdapter(String baseUrl, String token, String owner, String repository) {
        this(baseUrl, token, owner, repository, DEFAULT_TIMEOUT);
    }

    /**
     * 以指定超时构造适配器。
     *
     * @param baseUrl        Gitea 根地址；不可为空白
     * @param token          访问令牌；不可为空白
     * @param owner          仓库属主；不可为空白
     * @param repository     仓库名；不可为空白
     * @param requestTimeout 请求超时；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public GiteaAdapter(String baseUrl, String token, String owner, String repository,
                        Duration requestTimeout) {
        if (owner == null || owner.isBlank()) {
            throw new IllegalArgumentException("仓库属主不能为空");
        }
        if (repository == null || repository.isBlank()) {
            throw new IllegalArgumentException("仓库名不能为空");
        }
        this.support = new GitPlatformAdapterSupport(
                HttpClient.newBuilder().connectTimeout(requestTimeout).build(),
                baseUrl, token, requestTimeout);
        this.owner = owner.trim();
        this.repository = repository.trim();
    }

    @Override
    public PortCapability capability() {
        return new PortCapability(Map.of(PortCapability.DEGRADED, "false"));
    }

    @Override
    public String openIssue(IssueRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("提单请求不能为空");
        }
        String path = "/api/v1/repos/" + owner + "/" + repository + "/issues";
        Map<String, String> payload = GitPlatformAdapterSupport.fields();
        payload.put("title", request.title());
        payload.put("body", buildIssueBody(request));
        String response = support.post(path, GitPlatformAdapterSupport.toJson(payload));
        String issueNumber = GitPlatformAdapterSupport.extractField(response, "number");
        if (issueNumber == null) {
            throw new GitPlatformPort.GitPlatformException(
                    "Gitea 提单成功但响应中找不到 issue 编号，响应: " + response);
        }
        return owner + "/" + repository + "#" + issueNumber;
    }

    @Override
    public String submitFix(FixSubmission submission) {
        if (submission == null) {
            throw new IllegalArgumentException("修复提交不能为空");
        }
        String path = "/api/v1/repos/" + owner + "/" + repository + "/pulls";
        Map<String, String> payload = GitPlatformAdapterSupport.fields();
        payload.put("title", submission.title());
        payload.put("head", submission.branch());
        payload.put("base", submission.baseBranch());
        payload.put("body", buildPullRequestBody(submission));
        String response = support.post(path, GitPlatformAdapterSupport.toJson(payload));
        String pullNumber = GitPlatformAdapterSupport.extractField(response, "number");
        if (pullNumber == null) {
            throw new GitPlatformPort.GitPlatformException(
                    "Gitea 提交修复成功但响应中找不到 PR 编号，响应: " + response);
        }
        return owner + "/" + repository + "#" + pullNumber;
    }

    @Override
    public String triggerBuild(String fixRef) {
        if (fixRef == null || fixRef.isBlank()) {
            throw new IllegalArgumentException("合并请求标识不能为空");
        }
        // Gitea 的 Actions 通过 dispatch 事件触发；工作流名由部署侧约定。
        String path = "/api/v1/repos/" + owner + "/" + repository + "/actions/workflows/loop-verify/dispatches";
        Map<String, String> payload = GitPlatformAdapterSupport.fields();
        payload.put("ref", fixRef);
        payload.put("inputs[fix_ref]", fixRef);
        String response = support.post(path, GitPlatformAdapterSupport.toJson(payload));
        return fixRef + "@" + (response == null || response.isBlank() ? "dispatched" : response.trim());
    }

    /**
     * 构造提单正文 —— 失败取证与失败分类都要落进去。
     *
     * @param request 提单请求
     * @return 提单正文
     */
    private static String buildIssueBody(IssueRequest request) {
        StringBuilder builder = new StringBuilder(request.body());
        builder.append("\n\n## 失败分类\n\n").append(request.category());
        builder.append("\n\n## 失败取证\n\n");
        for (Map.Entry<String, String> entry : request.evidence().entrySet()) {
            builder.append("- **").append(entry.getKey()).append("**: ")
                    .append(entry.getValue()).append('\n');
        }
        return builder.toString();
    }

    /**
     * 构造 Pull Request 正文 —— 交付证据落在这里。
     *
     * @param submission 修复提交
     * @return PR 正文
     */
    private static String buildPullRequestBody(FixSubmission submission) {
        return "## 修复提交\n\n"
                + "- **修复分支**: " + submission.branch() + "\n"
                + "- **修复提交**: " + submission.commit() + "\n"
                + "- **目标分支**: " + submission.baseBranch() + "\n"
                + "\n## 自测结果\n\n"
                + submission.selfTestResult() + "\n";
    }
}
