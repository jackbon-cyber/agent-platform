package io.github.itaudio.agentplatform.spi.loop;

import io.github.itaudio.agentplatform.spi.port.CapabilityAware;
import java.util.Map;

/**
 * Git 平台端口 —— 闭环修复交付环节对外的边界。
 *
 * <p><b>为什么抽象成端口</b>：
 * GitLab 与 Gitea 都是合理的 Git 平台选型，只是本次本地验证环境只能跑后者。
 * 按平台既有的端口哲学（ADR-0001 / ADR-0004），实现选择应是配置项而非代码改动。
 *
 * <p><b>为什么本契约没有合并动作</b>：
 * 合并是人工闸门的最后一道。
 * <b>不给能力，比给能力再加限制更可靠</b> ——
 * 若端口提供 {@code merge}，AI 侧就可能调用它；
 * 不提供，则越权在物理上不可能发生。
 * FIX 线另有一层工具权限把 {@code git.merge} 标为 {@code DENY}，形成双重保障。
 * 详见 ADR-0012。
 *
 * <p><b>为什么标识一律用字符串</b>：
 * GitLab 的 Merge Request 与 Gitea 的 Pull Request 是不同概念，
 * 但在闭环契约里它们都是「修复交付的载体」。
 * 契约层不泄漏厂商差异，具体差异由实现内部处理。
 *
 * <p><b>零技术栈</b>：本接口只用 JDK 类型。
 */
public interface GitPlatformPort extends CapabilityAware {

    /** 端口标识 —— Git 平台的可插拔边界标识。 */
    String PORT_ID = "loop.git.platform";

    /**
     * 提单 —— 在 Git 平台上创建一个问题。
     *
     * @param request 提单请求；不可为 {@code null}
     * @return 提单标识；不可为 {@code null}
     * @throws IllegalArgumentException 请求非法时抛出
     * @throws GitPlatformException 提单失败时抛出（错误须可定位）
     */
    String openIssue(IssueRequest request);

    /**
     * 提交修复 —— 推送修复提交并创建合并请求。
     *
     * @param submission 修复提交；不可为 {@code null}
     * @return 合并请求标识；不可为 {@code null}
     * @throws IllegalArgumentException 提交非法时抛出
     * @throws GitPlatformException 提交失败时抛出（错误须可定位）
     */
    String submitFix(FixSubmission submission);

    /**
     * 触发构建 —— 对已提交的修复触发一次构建。
     *
     * @param fixRef 合并请求标识；不可为空白
     * @return 构建标识；不可为 {@code null}
     * @throws IllegalArgumentException 标识为空白时抛出
     * @throws GitPlatformException 触发失败时抛出（错误须可定位）
     */
    String triggerBuild(String fixRef);

    /**
     * 提单请求 —— 携带失败取证与失败分类。
     *
     * @param title     问题标题；不可为空白
     * @param body      问题正文；不可为空白
     * @param evidence  证据字段；不可为 {@code null}
     * @param category  失败分类；不可为 {@code null}
     */
    record IssueRequest(String title, String body,
                        Map<String, String> evidence, String category) {

        /**
         * 构造提单请求。
         *
         * @param title     问题标题；不可为空白
         * @param body      问题正文；不可为空白
         * @param evidence  证据字段；不可为 {@code null}
         * @param category  失败分类；不可为空白
         * @throws IllegalArgumentException 参数非法时抛出
         */
        public IssueRequest {
            if (title == null || title.isBlank()) {
                throw new IllegalArgumentException("问题标题不能为空");
            }
            if (body == null || body.isBlank()) {
                throw new IllegalArgumentException("问题正文不能为空");
            }
            if (evidence == null) {
                throw new IllegalArgumentException("证据字段不能为空");
            }
            if (category == null || category.isBlank()) {
                throw new IllegalArgumentException("失败分类不能为空");
            }
            evidence = Map.copyOf(evidence);
        }
    }

    /**
     * 修复提交 —— 携带修复分支、修复提交与自测结果。
     *
     * @param branch       修复分支；不可为空白
     * @param commit       修复提交标识；不可为空白
     * @param baseBranch   目标分支；不可为空白
     * @param selfTestResult 自测结果；不可为空白
     * @param title        合并请求标题；不可为空白
     */
    record FixSubmission(String branch, String commit, String baseBranch,
                         String selfTestResult, String title) {

        /**
         * 构造修复提交。
         *
         * @param branch         修复分支；不可为空白
         * @param commit         修复提交标识；不可为空白
         * @param baseBranch     目标分支；不可为空白
         * @param selfTestResult 自测结果；不可为空白
         * @param title          合并请求标题；不可为空白
         * @throws IllegalArgumentException 参数非法时抛出
         */
        public FixSubmission {
            if (branch == null || branch.isBlank()) {
                throw new IllegalArgumentException("修复分支不能为空");
            }
            if (commit == null || commit.isBlank()) {
                throw new IllegalArgumentException("修复提交标识不能为空");
            }
            if (baseBranch == null || baseBranch.isBlank()) {
                throw new IllegalArgumentException("目标分支不能为空");
            }
            if (selfTestResult == null || selfTestResult.isBlank()) {
                throw new IllegalArgumentException("自测结果不能为空");
            }
            if (title == null || title.isBlank()) {
                throw new IllegalArgumentException("合并请求标题不能为空");
            }
        }
    }

    /**
     * Git 平台的失败异常。
     *
     * <p>只携带字符串信息，零技术栈类型。
     */
    class GitPlatformException extends RuntimeException {

        /**
         * 以消息构造。
         *
         * @param message 错误消息；须可定位（指明操作与原因）
         */
        public GitPlatformException(String message) {
            super(message);
        }

        /**
         * 以消息与原因构造。
         *
         * @param message 错误消息；须可定位
         * @param cause   原因
         */
        public GitPlatformException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
