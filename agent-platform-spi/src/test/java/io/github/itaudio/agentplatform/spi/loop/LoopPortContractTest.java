package io.github.itaudio.agentplatform.spi.loop;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 闭环端口契约测试 —— 断言「契约里刻意没有什么」。
 *
 * <p><b>为什么断言缺失的方法</b>：
 * 「不给能力，比给能力再加限制更可靠」。
 * 契约里一旦出现 {@code merge} 或更新状态的方法，
 * 实现方就可能调用它 —— 而靠约定拦住它并不可靠。
 * 因此「不存在」本身是需要被测试保护的事实。
 */
class LoopPortContractTest {

    @Test
    @DisplayName("Git 平台端口的动作恰为三个，且不含合并")
    void git平台端口动作恰为三个且不含合并() {
        Set<String> 方法名 = Arrays.stream(GitPlatformPort.class.getDeclaredMethods())
                .map(Method::getName)
                .collect(Collectors.toSet());
        assertEquals(Set.of("openIssue", "submitFix", "triggerBuild"), 方法名,
                "Git 平台端口的动作集合必须是三个且不含合并");
        assertFalse(方法名.contains("merge"), "端口不得提供合并动作");
        assertFalse(方法名.contains("mergePullRequest"));
        assertFalse(方法名.contains("closeMergeRequest"));
    }

    @Test
    @DisplayName("任务表端口不提供更新或删除状态的接口 —— 覆盖在数据模型层面不可能")
    void 任务表端口不提供更新或删除状态的接口() {
        Set<String> 方法名 = Arrays.stream(LoopTaskTablePort.class.getDeclaredMethods())
                .map(Method::getName)
                .collect(Collectors.toSet());
        assertFalse(方法名.contains("updateState"), "不得提供更新状态的接口");
        assertFalse(方法名.contains("deleteRecord"), "不得提供删除记录的接口");
        assertFalse(方法名.contains("setState"), "不得提供设置状态的接口");
        assertTrue(方法名.contains("appendStateRecord"), "只能通过追加改变状态");
    }

    @Test
    @DisplayName("提单请求携带证据与失败分类")
    void 提单请求携带证据与失败分类() {
        GitPlatformPort.IssueRequest request = new GitPlatformPort.IssueRequest(
                "下单失败", "页面显示库存不足",
                java.util.Map.of("failureStep", "步骤三"), "CODE_DEFECT");
        assertEquals("CODE_DEFECT", request.category());
        assertEquals(1, request.evidence().size());
    }

    @Test
    @DisplayName("提单请求缺失败分类时被拒绝")
    void 提单请求缺失败分类时被拒绝() {
        assertThrows(IllegalArgumentException.class, () -> new GitPlatformPort.IssueRequest(
                "标题", "正文", java.util.Map.of(), " "));
        assertThrows(IllegalArgumentException.class, () -> new GitPlatformPort.IssueRequest(
                " ", "正文", java.util.Map.of(), "CODE_DEFECT"));
        assertThrows(IllegalArgumentException.class, () -> new GitPlatformPort.IssueRequest(
                "标题", "正文", null, "CODE_DEFECT"));
    }

    @Test
    @DisplayName("修复提交携带分支、提交与自测结果")
    void 修复提交携带分支提交与自测结果() {
        GitPlatformPort.FixSubmission submission = new GitPlatformPort.FixSubmission(
                "fix/loop-001", "abc123", "main", "自测通过", "修复下单失败");
        assertEquals("fix/loop-001", submission.branch());
        assertEquals("abc123", submission.commit());
        assertEquals("自测通过", submission.selfTestResult());
    }

    @Test
    @DisplayName("修复提交缺自测结果时被拒绝 —— 自测结果是交付证据的组成部分")
    void 修复提交缺自测结果时被拒绝() {
        assertThrows(IllegalArgumentException.class, () -> new GitPlatformPort.FixSubmission(
                "fix/loop-001", "abc123", "main", "  ", "标题"));
        assertThrows(IllegalArgumentException.class, () -> new GitPlatformPort.FixSubmission(
                "fix/loop-001", " ", "main", "自测通过", "标题"));
        assertThrows(IllegalArgumentException.class, () -> new GitPlatformPort.FixSubmission(
                "fix/loop-001", "abc123", "main", "自测通过", null));
    }

    @Test
    @DisplayName("两个端口的标识稳定")
    void 两个端口的标识稳定() {
        assertEquals("loop.task.table", LoopTaskTablePort.PORT_ID);
        assertEquals("loop.git.platform", GitPlatformPort.PORT_ID);
    }

    @Test
    @DisplayName("端口异常为运行时异常且只携带字符串信息")
    void 端口异常为运行时异常且只携带字符串信息() {
        LoopTaskTablePort.LoopTaskTableException taskException =
                new LoopTaskTablePort.LoopTaskTableException("任务项 t1 追加失败");
        assertTrue(taskException instanceof RuntimeException);
        assertTrue(taskException.getMessage().contains("t1"));

        GitPlatformPort.GitPlatformException gitException =
                new GitPlatformPort.GitPlatformException("提单失败");
        assertTrue(gitException instanceof RuntimeException);
    }

    @Test
    @DisplayName("状态记录不可变 —— 没有 setter")
    void 状态记录不可变() {
        for (Method method : LoopStateRecord.class.getDeclaredMethods()) {
            assertFalse(method.getName().startsWith("set"),
                    "状态记录不应有 setter: " + method.getName());
        }
    }
}
