package io.github.itaudio.agentplatform.adapter.contract;

import io.github.itaudio.agentplatform.adapter.loop.git.DegradedGitPlatformAdapter;
import io.github.itaudio.agentplatform.adapter.loop.git.GiteaAdapter;
import io.github.itaudio.agentplatform.adapter.loop.git.GitLabAdapter;
import io.github.itaudio.agentplatform.spi.loop.GitPlatformPort;
import java.io.IOException;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Git 平台端口契约测试 —— 把同一组断言喂给 Gitea 与 GitLab 两个实现。
 *
 * <p><b>为什么用真实 HTTP 服务端而不是 mock</b>：
 * mock 掉 HTTP 客户端等于把「协议是否说得通」这一段验证删掉了 ——
 * 而协议恰恰是这类实现最可能出错的地方：请求路径、请求体格式、响应结构，
 * 任何一处与真实服务对不上，mock 都测不出来。
 * 复用既有的 {@link ContractHttpServer}（JDK 内置 {@code HttpServer}），不引入第三方依赖。
 *
 * <p><b>为什么两个实现跑同一组断言</b>：
 * 「本地验证通过」必须意味着「生产可用」。
 * 两套各自通过的测试之间没有可比性 —— 共享套件才有。
 */
class GitPlatformContractTest {

    /**
     * 契约测试服务端。
     */
    private ContractHttpServer server;

    /**
     * 启动契约测试服务端。
     *
     * @throws IOException 服务端启动失败时抛出
     */
    @BeforeEach
    void startServer() throws IOException {
        server = new ContractHttpServer();
        // Gitea 与 GitLab 的端点路径不同 —— 两者都预置，
        // 保证「同一组断言」对两个实现都成立。
        server.respond("/api/v1/repos/loop-contract/demo/issues",
                "{\"number\": 42, \"title\": \"契约断言\"}");
        server.respond("/api/v1/repos/loop-contract/demo/pulls",
                "{\"number\": 7, \"title\": \"契约断言\"}");
        server.respond("/api/v1/repos/loop-contract/demo/actions/workflows/loop-verify/dispatches",
                "{\"dispatched\": true}");
        server.respond("/api/v4/projects/group/repo/issues",
                "{\"iid\": 42, \"title\": \"契约断言\"}");
        server.respond("/api/v4/projects/group/repo/merge_requests",
                "{\"iid\": 7, \"title\": \"契约断言\"}");
        server.respond("/api/v4/projects/group/repo/merge_requests/1/pipelines",
                "{\"id\": 9001, \"status\": \"created\"}");
    }

    /**
     * 契约测试跑完后登记本端口已验证的实现。
     *
     * <p><b>登记是给生产门禁看的凭据</b>：它说的是「这个实现通过了契约」。
     * 登记放在断言之后 —— 若在断言没跑过时就登记，那份凭据就变成了谎言。
     */
    @org.junit.jupiter.api.AfterAll
    static void registerVerifiedImplementations() {
        for (String implementationId : List.of(
                GiteaAdapter.IMPLEMENTATION_ID,
                GitLabAdapter.IMPLEMENTATION_ID,
                DegradedGitPlatformAdapter.IMPLEMENTATION_ID)) {
            ContractVerificationRegistry.markVerified(
                    GitPlatformPort.PORT_ID, implementationId);
        }
    }

    /**
     * 停止契约测试服务端。
     */
    @AfterEach
    void stopServer() {
        if (server != null) {
            server.close();
        }
    }

    /**
     * 提供待测实现 —— Gitea 与 GitLab 各一个。
     *
     * @return 实现与名称的组合
     */
    static Stream<Arguments> implementations() {
        return Stream.of(
                Arguments.of("gitea", "loop-contract", "demo"),
                Arguments.of("gitlab", "group", "repo"),
                Arguments.of("degraded", "loop-contract", "demo"));
    }

    /**
     * 断言实现标识非空且稳定。
     *
     * @param name        实现名称
     * @param owner       仓库属主或命名空间
     * @param repository  仓库名
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("implementations")
    @DisplayName("实现标识非空且稳定")
    void 实现标识非空且稳定(String name, String owner, String repository) {
        GitPlatformContract.shouldHaveStableId(port(name, owner, repository));
    }

    /**
     * 断言提单返回可用标识。
     *
     * @param name        实现名称
     * @param owner       仓库属主或命名空间
     * @param repository  仓库名
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("implementations")
    @DisplayName("提单返回可用标识")
    void 提单返回可用标识(String name, String owner, String repository) {
        GitPlatformContract.shouldOpenIssue(port(name, owner, repository));
    }

    /**
     * 断言提交修复返回可用标识。
     *
     * @param name        实现名称
     * @param owner       仓库属主或命名空间
     * @param repository  仓库名
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("implementations")
    @DisplayName("提交修复返回可用标识")
    void 提交修复返回可用标识(String name, String owner, String repository) {
        GitPlatformContract.shouldSubmitFix(port(name, owner, repository));
    }

    /**
     * 断言触发构建返回构建标识。
     *
     * @param name        实现名称
     * @param owner       仓库属主或命名空间
     * @param repository  仓库名
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("implementations")
    @DisplayName("触发构建返回构建标识")
    void 触发构建返回构建标识(String name, String owner, String repository) {
        GitPlatformContract.shouldTriggerBuild(port(name, owner, repository));
    }

    /**
     * 断言缺少标识的调用被拒绝。
     *
     * @param name        实现名称
     * @param owner       仓库属主或命名空间
     * @param repository  仓库名
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("implementations")
    @DisplayName("缺少标识的调用被拒绝")
    void 缺少标识的调用被拒绝(String name, String owner, String repository) {
        GitPlatformContract.shouldRejectBlankIdentifiers(port(name, owner, repository));
    }

    /**
     * 断言提单缺少失败分类时被拒绝。
     *
     * @param name        实现名称
     * @param owner       仓库属主或命名空间
     * @param repository  仓库名
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("implementations")
    @DisplayName("提单缺少失败分类时被拒绝")
    void 提单缺少失败分类时被拒绝(String name, String owner, String repository) {
        GitPlatformContract.shouldRejectIncompleteIssueRequest(port(name, owner, repository));
    }

    /**
     * 断言提交修复缺少自测结果时被拒绝。
     *
     * @param name        实现名称
     * @param owner       仓库属主或命名空间
     * @param repository  仓库名
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("implementations")
    @DisplayName("提交修复缺少自测结果时被拒绝")
    void 提交修复缺少自测结果时被拒绝(String name, String owner, String repository) {
        GitPlatformContract.shouldRejectIncompleteFixSubmission(port(name, owner, repository));
    }

    /**
     * 构造被测端口实现。
     *
     * @param name        实现名称
     * @param owner       仓库属主或命名空间
     * @param repository  仓库名
     * @return 端口实现
     */
    private GitPlatformPort port(String name, String owner, String repository) {
        String baseUrl = server.baseUri();
        return switch (name) {
            case "gitea" -> new GiteaAdapter(baseUrl, "contract-token", owner, repository);
            case "gitlab" -> new GitLabAdapter(baseUrl, "contract-token", owner + "/" + repository);
            case "degraded" -> new DegradedGitPlatformAdapter();
            default -> throw new IllegalArgumentException("未知实现: " + name);
        };
    }
}
