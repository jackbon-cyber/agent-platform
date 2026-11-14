package com.company.bj.agent.platform.plugin;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;

/**
 * {@code agent:run} —— 在本地进程内运行智能体，不依赖完整平台服务栈。
 *
 * <p><b>本期状态：P3 推迟至后续变更</b>（tasks.md 8.10）。
 *
 * <p><b>「登记 ≠ 已实现」范式</b>（R-T5-6 / R-T5-7）：
 * 本 goal <b>已被登记</b>，但<b>尚未实现</b>本地运行。
 * 因此它<b>必须失败</b>且消息可定位，绝不静默成功 ——
 * 静默成功会让开发者以为智能体跑起来了，实际什么也没发生。
 *
 * <p><b>为什么本期不做</b>：
 * 本地运行要求在 Maven 进程内装配并驱动一个智能体，
 * 需要 {@code agent-platform-runtime} 的运行时装配入口
 * （该模块本期只有骨架，无运行时装配实现）。
 * 强行做一个「能启动但不真跑」的空壳，
 * 只会制造「以为在跑、其实没跑」的假象 —— 那比明确报错更糟。
 */
@Mojo(
        name = "run",
        defaultPhase = LifecyclePhase.VALIDATE,
        requiresProject = true,
        threadSafe = true)
public final class RunMojo extends AbstractMojo {

    /** 智能体定义文件（相对工程根目录）。 */
    @Parameter(property = "agent.specFile", defaultValue = "src/main/resources/agent.yaml")
    private String specFile;

    /** 工程根目录。 */
    @Parameter(defaultValue = "${project.basedir}", readonly = true)
    private File basedir;

    /**
     * 执行本地运行。
     *
     * @throws MojoFailureException 始终抛出 —— 本 goal 本期尚未实现
     * @throws MojoExecutionException 不会由本 goal 抛出
     */
    @Override
    public void execute() throws MojoFailureException, MojoExecutionException {
        Path specPath = basedir.toPath().resolve(specFile).normalize();
        boolean specPresent = Files.isRegularFile(specPath);

        throw new MojoFailureException(
                "agent:run 本期尚未实现（P3 推迟至后续变更）。"
                        + "本次调用未启动任何智能体，也未建立任何会话。"
                        + (specPresent
                                ? "已找到智能体定义: " + specPath
                                : "未找到智能体定义: " + specPath)
                        + "依赖不满足时的诊断信息：本 goal 需要 agent-platform-runtime 的运行时装配入口，"
                        + "该能力在本期变更中尚未落地（该模块目前只有构建骨架）。"
                        + "本期可用的替代路径: 在工程内写一个调用 agent-platform-core 装配门面的"
                        + "main 方法或集成测试，用它来验证定义能否装配。");
    }

    /**
     * 智能体定义文件路径。
     *
     * @return 相对路径
     */
    String specFile() {
        return specFile;
    }

    /**
     * 工程根目录。
     *
     * @return 根目录
     */
    File basedir() {
        return basedir;
    }
}
