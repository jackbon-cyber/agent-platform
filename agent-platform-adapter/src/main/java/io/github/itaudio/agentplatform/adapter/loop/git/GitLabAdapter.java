package io.github.itaudio.agentplatform.adapter.loop.git;

import io.github.itaudio.agentplatform.spec.PortImplementationIds;
import io.github.itaudio.agentplatform.spi.loop.GitPlatformPort;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Map;

/**
 * GitLab 平台的闭环适配器 —— 生产用的实现。
 *
 * <p><b>与 Gitea 的差异只体现在端点与响应字段上</b>：
 * GitLab 用 Merge Request（而非 Pull Request），用 Pipeline（而非 Actions）。
 * 契约层看不见这些差异 —— 这正是端口抽象的目的。
 *
 * <p><b>本实现不提供合并</b>：端口不提供该方法，实现也不提供 ——
 * 合并是人工闸门，见 ADR-0012。
 *
 * <p><b>为什么用 {@code /api/v4} 而非项目级路径前缀</b>：
 * 用项目级路径（{@code /api/v4/projects/<id>}/...）需要先查项目 ID，
 * 多一次往返；用「URL 编码的命名空间路径」是 GitLab 官方支持的等价写法，
 * 少一次往返。生产实现选后者。
 */
public final class GitLabAdapter implements GitPlatformPort {

    /** 实现标识 —— 装配期按此选定实现。 */
    public static final String IMPLEMENTATION_ID = PortImplementationIds.LOOP_GIT_PLATFORM_GITLAB;

    /** 端口标识 —— Git 平台的可插拔边界标识。 */
    public static final String PORT_ID = GitPlatformPort.PORT_ID;

    /** 默认请求超时。 */
    private static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(30);

    /**
     * 共享支撑。
     */
    private final GitPlatformAdapterSupport support;

    /**
     * 项目路径（命名空间/仓库名）的 URL 编码形式 —— 用于拼接端点。
     */
    private final String encodedProjectPath;

    /**
     * 项目路径（命名空间/仓库名）的原始形式 —— 用于生成可读的引用标识。
     */
    private final String displayProjectPath;

    /**
     * 以默认超时构造适配器。
     *
     * @param baseUrl     GitLab 根地址；不可为空白
     * @param token       访问令牌；不可为空白
     * @param projectPath 项目路径，如 {@code group/repo}；不可为空白
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public GitLabAdapter(String baseUrl, String token, String projectPath) {
        this(baseUrl, token, projectPath, DEFAULT_TIMEOUT);
    }

    /**
     * 以指定超时构造适配器。
     *
     * @param baseUrl        GitLab 根地址；不可为空白
     * @param token          访问令牌；不可为空白
     * @param projectPath    项目路径；不可为空白
     * @param requestTimeout 请求超时；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public GitLabAdapter(String baseUrl, String token, String projectPath,
                         Duration requestTimeout) {
        if (projectPath == null || projectPath.isBlank()) {
            throw new IllegalArgumentException("项目路径不能为空");
        }
        this.support = new GitPlatformAdapterSupport(
                HttpClient.newBuilder().connectTimeout(requestTimeout).build(),
                baseUrl, token, requestTimeout);
        this.displayProjectPath = projectPath.trim();
        this.encodedProjectPath = urlEncode(this.displayProjectPath);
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
        String path = "/api/v4/projects/" + encodedProjectPath + "/issues";
        Map<String, String> payload = GitPlatformAdapterSupport.fields();
        payload.put("title", request.title());
        payload.put("description", buildIssueDescription(request));
        String response = support.post(path, GitPlatformAdapterSupport.toJson(payload));
        String issueIid = GitPlatformAdapterSupport.extractField(response, "iid");
        if (issueIid == null) {
            throw new GitPlatformPort.GitPlatformException(
                    "GitLab 提单成功但响应中找不到 issue iid，响应: " + response);
        }
        return displayProjectPath + "#" + issueIid;
    }

    @Override
    public String submitFix(FixSubmission submission) {
        if (submission == null) {
            throw new IllegalArgumentException("修复提交不能为空");
        }
        String path = "/api/v4/projects/" + encodedProjectPath + "/merge_requests";
        Map<String, String> payload = GitPlatformAdapterSupport.fields();
        payload.put("title", submission.title());
        payload.put("source_branch", submission.branch());
        payload.put("target_branch", submission.baseBranch());
        payload.put("description", buildMergeRequestDescription(submission));
        String response = support.post(path, GitPlatformAdapterSupport.toJson(payload));
        String mergeRequestIid = GitPlatformAdapterSupport.extractField(response, "iid");
        if (mergeRequestIid == null) {
            throw new GitPlatformPort.GitPlatformException(
                    "GitLab 提交修复成功但响应中找不到 MR iid，响应: " + response);
        }
        return displayProjectPath + "#" + mergeRequestIid;
    }

    @Override
    public String triggerBuild(String fixRef) {
        if (fixRef == null || fixRef.isBlank()) {
            throw new IllegalArgumentException("合并请求标识不能为空");
        }
        // GitLab 通过触发 Pipeline 事件触发流水线；
        // 触发的是与该 MR 关联的流水线，因此先取 MR 的 pipeline 触发参数。
        String path = "/api/v4/projects/" + encodedProjectPath + "/merge_requests/" + fixRef + "/pipelines";
        Map<String, String> payload = GitPlatformAdapterSupport.fields();
        payload.put("ref", "main");
        String response = support.post(path, GitPlatformAdapterSupport.toJson(payload));
        String pipelineId = GitPlatformAdapterSupport.extractField(response, "id");
        return pipelineId == null ? fixRef + "@pipeline-pending" : fixRef + "@" + pipelineId;
    }

    /**
     * 构造提单描述 —— 失败取证与失败分类都要落进去。
     *
     * @param request 提单请求
     * @return 提单描述
     */
    private static String buildIssueDescription(IssueRequest request) {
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
     * 构造 Merge Request 描述 —— 交付证据落在这里。
     *
     * @param submission 修复提交
     * @return MR 描述
     */
    private static String buildMergeRequestDescription(FixSubmission submission) {
        return "## 修复提交\n\n"
                + "- **修复分支**: " + submission.branch() + "\n"
                + "- **修复提交**: " + submission.commit() + "\n"
                + "- **目标分支**: " + submission.baseBranch() + "\n"
                + "\n## 自测结果\n\n"
                + submission.selfTestResult() + "\n";
    }

    /**
     * 对项目路径做 URL 编码 —— {@code group/repo} 须编码为 {@code group%2Frepo}。
     *
     * @param path 项目路径；不可为空白
     * @return 编码后的路径
     */
    private static String urlEncode(String path) {
        return path.replace("/", "%2F");
    }
}
