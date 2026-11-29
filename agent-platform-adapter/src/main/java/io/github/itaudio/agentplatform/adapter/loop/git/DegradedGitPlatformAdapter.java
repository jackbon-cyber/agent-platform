package io.github.itaudio.agentplatform.adapter.loop.git;

import io.github.itaudio.agentplatform.spec.PortImplementationIds;
import io.github.itaudio.agentplatform.spi.loop.GitPlatformPort;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Git 平台的降级实现 —— Git 平台不可用时使用。
 *
 * <p><b>降级做什么、明确不做什么</b>：
 * 降级实现<b>不伪造</b>提单与合并请求的远端标识。
 * 它把动作记录在本地，返回一个明确标注为「降级」的本地标识 ——
 * 调用方能看出「这个提单没有真的进 Git 平台」。
 *
 * <p><b>为什么不用一个看起来像真的标识</b>：
 * 若降级实现返回 {@code owner/repo#42} 这种格式，
 * 调用方与读日志的人会以为提单成功了。
 * 而「提单没进 Git 平台」这件事一旦被误判为成功，
 * 后续的修复分支推送、复验依据都会指向一个不存在的 MR ——
 * 闭环的证据链会指向空处。
 * 因此降级标识带明确的 {@code local-} 前缀。
 *
 * <p><b>为什么它仍然实现三个动作</b>：
 * 端口契约要求三个动作都可调用。
 * 降级实现的语义是「动作被记录但未真正执行」，
 * 而不是「动作不可用」—— 后者会让调用方直接崩掉，
 * 而降级存在的意义恰恰是让流程能继续。
 *
 * <p><b>必须如实声明降级</b>：{@link #capability()} 声明 {@code degraded = "true"}。
 */
public final class DegradedGitPlatformAdapter implements GitPlatformPort {

    /** 实现标识 —— 装配期按此选定实现。 */
    public static final String IMPLEMENTATION_ID =
            PortImplementationIds.LOOP_GIT_PLATFORM_DEGRADED;

    /** 端口标识 —— Git 平台的可插拔边界标识。 */
    public static final String PORT_ID = GitPlatformPort.PORT_ID;

    /** 降级标识前缀 —— 让调用方一眼看出动作没有真正执行。 */
    public static final String LOCAL_REF_PREFIX = "local-";

    /**
     * 本地动作计数器 —— 用来给降级标识编号。
     */
    private final AtomicLong sequence = new AtomicLong();

    @Override
    public PortCapability capability() {
        return new PortCapability(Map.of(PortCapability.DEGRADED, "true"));
    }

    @Override
    public String openIssue(IssueRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("提单请求不能为空");
        }
        return LOCAL_REF_PREFIX + "issue-" + sequence.incrementAndGet();
    }

    @Override
    public String submitFix(FixSubmission submission) {
        if (submission == null) {
            throw new IllegalArgumentException("修复提交不能为空");
        }
        return LOCAL_REF_PREFIX + "fix-" + sequence.incrementAndGet();
    }

    @Override
    public String triggerBuild(String fixRef) {
        if (fixRef == null || fixRef.isBlank()) {
            throw new IllegalArgumentException("合并请求标识不能为空");
        }
        return fixRef + "@" + LOCAL_REF_PREFIX + "build-" + sequence.incrementAndGet();
    }
}
