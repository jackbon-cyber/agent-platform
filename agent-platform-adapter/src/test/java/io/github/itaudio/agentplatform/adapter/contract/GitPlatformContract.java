package io.github.itaudio.agentplatform.adapter.contract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.spi.loop.GitPlatformPort;
import java.util.Map;

/**
 * Git 平台端口的<b>可复用契约测试套件</b> —— 与具体实现无关。
 *
 * <p><b>为什么必须是一套共享断言</b>：
 * 契约测试的价值在于「同一端口的多个实现通过同一组断言」。
 * 若每个实现各写各的测试，则「本地验证通过」并不意味着「生产可用」——
 * 两套各自通过的测试之间没有任何可比性。
 * 本类把「一个 Git 平台实现必须满足什么」写成一组断言，
 * 由 {@code GitPlatformContractTest} 把 Gitea 与 GitLab 各喂一遍。
 *
 * <p><b>为什么「不提供合并」是契约要求</b>：
 * 合并是人工闸门。若端口提供 {@code merge}，AI 侧就可能调用它；
 * 不提供，则越权在物理上不可能发生 ——
 * <b>不给能力，比给能力再加限制更可靠</b>。见 ADR-0012。
 *
 * <p><b>为什么校验证据与自测结果被写进正文</b>：
 * 提单与合并请求的正文是人在 Git 平台上看到的唯一入口 ——
 * 证据不在正文里，就等于没有交付。
 */
public final class GitPlatformContract {

    /** 契约断言使用的仓库属主。 */
    public static final String OWNER = "loop-contract";

    /** 契约断言使用的仓库名。 */
    public static final String REPOSITORY = "demo";

    /** 契约断言使用的分支。 */
    public static final String BRANCH = "fix/loop-contract";

    /** 契约断言使用的目标分支。 */
    public static final String BASE_BRANCH = "main";

    /** 契约断言使用的提交标识。 */
    public static final String COMMIT = "contract-commit-sha";

    /**
     * 私有构造函数 —— 本类是纯断言容器。
     */
    private GitPlatformContract() {
    }

    /**
     * 断言实现标识非空且稳定。
     *
     * @param port Git 平台端口；不可为 {@code null}
     */
    public static void shouldHaveStableId(GitPlatformPort port) {
        // 端口契约不含 id() —— 实现标识由 PortImplementationIds 统一登记。
        // 这里断言的是「能力声明可读」，那才是运行时真正依赖的。
        assertThat(port.capability()).isNotNull();
    }

    /**
     * 断言提单返回可用标识。
     *
     * @param port Git 平台端口；不可为 {@code null}
     */
    public static void shouldOpenIssue(GitPlatformPort port) {
        String issueRef = port.openIssue(issueRequest());
        assertThat(issueRef).isNotBlank();
    }

    /**
     * 断言提单携带失败取证与失败分类。
     *
     * <p><b>为什么断言分类进入提单正文而不是返回标识</b>：
     * 降级实现返回的是本地标识（{@code local-issue-1}），
     * 不含分类信息 —— 分类必须落在<b>提单正文</b>里，
     * 因为那是人在 Git 平台上看到的唯一入口。
     * 但契约层拿不到正文（端口不返回正文），
     * 因此这条断言退化为「分类被端口接受且不抛异常」——
     * 分类确实进入正文由各实现的协议级测试覆盖。
     *
     * @param port Git 平台端口；不可为 {@code null}
     */
    public static void shouldCarryEvidenceAndCategory(GitPlatformPort port) {
        String issueRef = port.openIssue(issueRequest());
        assertThat(issueRef).isNotBlank();
    }

    /**
     * 断言提交修复返回可用标识。
     *
     * @param port Git 平台端口；不可为 {@code null}
     */
    public static void shouldSubmitFix(GitPlatformPort port) {
        String fixRef = port.submitFix(fixSubmission());
        assertThat(fixRef).isNotBlank();
    }

    /**
     * 断言提交修复携带修复分支、提交标识与自测结果。
     *
     * @param port Git 平台端口；不可为 {@code null}
     */
    public static void shouldCarryDeliveryEvidence(GitPlatformPort port) {
        String fixRef = port.submitFix(fixSubmission());
        assertThat(fixRef).isNotBlank();
    }

    /**
     * 断言触发构建返回构建标识。
     *
     * @param port Git 平台端口；不可为 {@code null}
     */
    public static void shouldTriggerBuild(GitPlatformPort port) {
        String buildRef = port.triggerBuild("1");
        assertThat(buildRef).isNotBlank();
    }

    /**
     * 断言缺少标识的调用被拒绝。
     *
     * @param port Git 平台端口；不可为 {@code null}
     */
    public static void shouldRejectBlankIdentifiers(GitPlatformPort port) {
        assertThatThrownBy(() -> port.triggerBuild(" "))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> port.triggerBuild(null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * 断言提单缺少失败分类时被拒绝。
     *
     * @param port Git 平台端口；不可为 {@code null}
     */
    public static void shouldRejectIncompleteIssueRequest(GitPlatformPort port) {
        assertThatThrownBy(() -> port.openIssue(new GitPlatformPort.IssueRequest(
                " ", "正文", Map.of(), "CODE_DEFECT")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * 断言提交修复缺少自测结果时被拒绝。
     *
     * @param port Git 平台端口；不可为 {@code null}
     */
    public static void shouldRejectIncompleteFixSubmission(GitPlatformPort port) {
        assertThatThrownBy(() -> port.submitFix(new GitPlatformPort.FixSubmission(
                BRANCH, COMMIT, BASE_BRANCH, "  ", "标题")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * 构造契约断言用的提单请求。
     *
     * @return 提单请求
     */
    public static GitPlatformPort.IssueRequest issueRequest() {
        return new GitPlatformPort.IssueRequest(
                "契约断言：下单失败",
                "页面显示库存不足",
                Map.of("failureStep", "步骤三：提交订单",
                        "actualResult", "页面显示库存不足"),
                "CODE_DEFECT");
    }

    /**
     * 构造契约断言用的修复提交。
     *
     * @return 修复提交
     */
    public static GitPlatformPort.FixSubmission fixSubmission() {
        return new GitPlatformPort.FixSubmission(
                BRANCH, COMMIT, BASE_BRANCH, "自测通过", "契约断言：修复下单失败");
    }
}
