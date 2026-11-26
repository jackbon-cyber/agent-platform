package io.github.itaudio.agentplatform.plugin;

import io.github.itaudio.agentplatform.adapter.FrameworkAgentInvoker;
import io.github.itaudio.agentplatform.core.AgentAssembler;
import io.github.itaudio.agentplatform.core.capability.DefaultCapabilityWiring;
import io.github.itaudio.agentplatform.core.capability.DefaultCapabilityWiringOptions;
import io.github.itaudio.agentplatform.core.registry.DefaultCapabilityRegistry;
import io.github.itaudio.agentplatform.runtime.RuntimeCapabilityContext;
import io.github.itaudio.agentplatform.runtime.tenant.DefaultTenantResolver;
import io.github.itaudio.agentplatform.spi.capability.AgentHandle;
import io.github.itaudio.agentplatform.spi.capability.AgentInvoker;
import io.github.itaudio.agentplatform.spec.AgentSpec;
import io.github.itaudio.agentplatform.spec.SpecViolation;
import io.github.itaudio.agentplatform.spec.yaml.AgentSpecParser;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;

/**
 * {@code agent:run} —— 在本地进程内运行智能体，不依赖完整平台服务栈。
 *
 * <p><b>它做什么</b>：读取工程内的智能体定义 → 装配出可运行的智能体 →
 * 驱动它执行一次输入 → 把响应输出到控制台。
 *
 * <p><b>「运行成功」的唯一含义</b>：智能体<b>被真正驱动并产出了响应</b>。
 * 装配失败、模型不可达、调用失败 —— 一律以失败结束，
 * 绝不出现「什么都没跑却报告成功」的情况。
 * 这条底线由 {@code RunMojoGuardTest} 钉住。
 *
 * <p><b>需要模型可达</b>：框架在<b>装配期</b>就解析模型标识，
 * 而真实模型需要 API Key 与网络 —— 因此本地运行需要用户提供模型凭据
 * （环境变量）。这是真实依赖，本 goal 不注册替身模型 ——
 * 对着假模型跑通是调试一个假象，不是调试真实智能体。
 * 主规格说的是「无需依赖完整的平台服务栈」，没说「无需模型」。
 *
 * <p><b>为什么是单轮而不是交互式 REPL</b>：Maven goal 的语义是构建期任务，
 * 交互式 REPL 与之矛盾；规格的场景也是「触发生成本地运行并<b>提供了输入</b>」。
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

    /** 本次运行的输入文本。 */
    @Parameter(property = "agent.input")
    private String input;

    /** 会话标识。 */
    @Parameter(property = "agent.sessionId", defaultValue = "agent-run-local")
    private String sessionId;

    /** 调用超时秒数。 */
    @Parameter(property = "agent.timeoutSeconds", defaultValue = "60")
    private int timeoutSeconds;

    /**
     * 执行本地运行。
     *
     * @throws MojoFailureException 运行失败（读取 / 解析 / 装配 / 调用任一阶段失败）时抛出
     * @throws MojoExecutionException 不会由本 goal 抛出
     */
    @Override
    public void execute() throws MojoFailureException, MojoExecutionException {
        Path specPath = basedir.toPath().resolve(specFile).normalize();

        // ① 读定义 —— 读不到就是失败，绝不静默继续。
        String yaml;
        try {
            yaml = Files.readString(specPath, StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw new MojoFailureException(
                    "运行失败于读取定义阶段：读不到智能体定义文件 " + specPath
                            + "（" + exception.getMessage() + "）");
        }

        // ② 解析定义 —— 复用既有严格解析器，不另写一套规则。
        List<SpecViolation> violations = AgentSpecParser.parseStrict(yaml);
        if (!violations.isEmpty()) {
            throw new MojoFailureException(
                    "运行失败于定义解析阶段：智能体定义 " + specPath + " 不合法：\n"
                            + formatViolations(violations));
        }
        AgentSpec spec = AgentSpecParser.parse(yaml);

        // ③ 装配 —— 失败属装配期，与调用期失败区分开。
        AgentHandle handle;
        try {
            handle = assemble(spec);
        } catch (RuntimeException failure) {
            throw new MojoFailureException(
                    "运行失败于装配阶段：智能体装配未完成（"
                            + describe(failure) + "）。"
                            + "若失败原因为模型未解析，请确认模型标识在定义中正确、"
                            + "且模型凭据已通过环境变量提供。");
        }

        // ④ 调用 —— 失败属调用期。
        AgentInvoker invoker = new FrameworkAgentInvoker(Duration.ofSeconds(timeoutSeconds));
        AgentInvoker.InvocationResult result;
        try {
            result = invoker.invoke(handle, sessionId, input == null ? "" : input);
        } catch (RuntimeException failure) {
            throw new MojoFailureException(
                    "运行失败于调用阶段：智能体调用未能完成（" + describe(failure) + "）");
        }

        if (!result.success()) {
            throw new MojoFailureException(
                    "运行失败于调用阶段：" + result.error());
        }

        // ⑤ 输出响应 —— 运行成功的唯一含义是「产出了响应」。
        getLog().info("智能体响应: " + result.output());
    }

    /**
     * 装配出可运行的智能体。
     *
     * <p><b>走平台的默认能力装配</b>：注册表里注册平台已实现的能力，
     * 否则脚手架生成的工程（预置了 8 项能力）会在装配期报「能力未注册」。
     * 注册 ≠ 启用 —— 装配时仍然只装配定义显式声明过的那几项。
     *
     * @param spec 智能体定义
     * @return 智能体句柄
     */
    private AgentHandle assemble(AgentSpec spec) {
        DefaultCapabilityRegistry registry = DefaultCapabilityRegistry.withAdapterBuilder();
        DefaultCapabilityWiring.registerInto(
                registry,
                new DefaultCapabilityWiringOptions(
                        DefaultCapabilityWiring.DEFAULT_SKILLS_ROOT,
                        DefaultCapabilityWiring.DEFAULT_MEMORY_OWNER_KEY,
                        new DefaultTenantResolver("local-run"),
                        DefaultCapabilityWiring::selectSandboxBackend));
        AgentAssembler assembler = AgentAssembler.create(registry);
        return assembler.assemble(spec, RuntimeCapabilityContext.create(
                spec, new DefaultTenantResolver("local-run")));
    }

    /**
     * 格式化违规项。
     *
     * @param violations 违规项
     * @return 逐条列出的文本
     */
    private static String formatViolations(List<SpecViolation> violations) {
        StringBuilder builder = new StringBuilder();
        for (SpecViolation violation : violations) {
            builder.append("  - ").append(violation.message());
            if (violation.line() != null) {
                builder.append("（第 ").append(violation.line()).append(" 行");
                if (violation.column() != null) {
                    builder.append("第 ").append(violation.column()).append(" 列");
                }
                builder.append("）");
            }
            builder.append('\n');
        }
        return builder.toString();
    }

    /**
     * 描述异常 —— 取可定位信息，但不含堆栈。
     *
     * @param failure 异常
     * @return 可定位的描述
     */
    private static String describe(RuntimeException failure) {
        String message = failure.getMessage();
        if (message == null || message.isBlank()) {
            return failure.getClass().getSimpleName();
        }
        return failure.getClass().getSimpleName() + ": " + message;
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
