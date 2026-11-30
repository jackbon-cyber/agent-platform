package io.github.itaudio.agentplatform.loop;

import io.github.itaudio.agentplatform.core.capability.loop.LoopGitPlatformRegistry;
import io.github.itaudio.agentplatform.core.capability.loop.LoopTaskTableRegistry;
import io.github.itaudio.agentplatform.spi.loop.GitPlatformPort;
import io.github.itaudio.agentplatform.spi.loop.LoopTaskTablePort;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 闭环装配校验器 —— 在<b>装配期</b>核对闭环所需的端口是否真的接上了。
 *
 * <p><b>为什么必须有装配期校验</b>：
 * 闭环层的两条端口都是<b>部署级</b>设施 ——
 * 任务表是四条 Loop 之间的交接介质，Git 平台是提单与提 MR 的落点。
 * 它们没接上时，闭环不会「报错」，而是<b>看起来在跑但什么都没交接</b>：
 * 发现线把问题发现了，却没有落点可写；修复线提了单，却没提到任何地方。
 * 这类「静默空转」是闭环最危险的失效模式 ——
 * 它不会触发任何异常，只会让闭环看起来完成了。
 *
 * <p><b>为什么校验在装配期而不是运行期</b>：
 * 装配期是平台唯一一次能看清全貌的时刻 ——
 * 那时所有选中的实现都还没被使用。
 * 到了运行期才发现没接上，症状已经表现为「跑了半天没闭环」，
 * 而病因在部署那一刻就已经存在。
 *
 * <p><b>为什么降级不直接判失败</b>：
 * 降级实现（内存态任务表、本地记录 Git 平台）是<b>合法</b>的部署形态 ——
 * 本地验证、演示环境都用它。
 * 因此降级不算错误，但必须<b>显式可见</b> ——
 * 校验结果里明确列出「哪一项降级了、为什么」，
 * 让部署者知道「我现在跑的闭环状态存在内存里，进程一退就没了」。
 *
 * <p><b>零技术栈</b>：本类只用 JDK 类型与平台自身的契约。
 */
public final class LoopAssemblyValidator {

    /** 校验结果 —— 装配期核对的结论。 */
    public record ValidationResult(
            boolean valid,
            List<String> errors,
            List<String> degradations) {

        /**
         * 规范化构造：集合不可为 {@code null}。
         *
         * @throws IllegalArgumentException 参数为 {@code null} 时抛出
         */
        public ValidationResult {
            if (errors == null || degradations == null) {
                throw new IllegalArgumentException("校验结论的列表不能为空");
            }
            errors = List.copyOf(errors);
            degradations = List.copyOf(degradations);
        }

        /**
         * 返回全部问题 —— 错误在前，降级在后。
         *
         * @return 问题描述列表
         */
        public List<String> problems() {
            List<String> all = new ArrayList<>(errors);
            all.addAll(degradations);
            return List.copyOf(all);
        }
    }

    /** 任务表注册表。 */
    private final LoopTaskTableRegistry taskTableRegistry;

    /** Git 平台注册表。 */
    private final LoopGitPlatformRegistry gitPlatformRegistry;

    /**
     * 以两个注册表构造校验器。
     *
     * @param taskTableRegistry  任务表注册表；不可为 {@code null}
     * @param gitPlatformRegistry Git 平台注册表；不可为 {@code null}
     * @throws IllegalArgumentException 参数为 {@code null} 时抛出
     */
    public LoopAssemblyValidator(
            LoopTaskTableRegistry taskTableRegistry,
            LoopGitPlatformRegistry gitPlatformRegistry) {
        if (taskTableRegistry == null) {
            throw new IllegalArgumentException("任务表注册表不能为空");
        }
        if (gitPlatformRegistry == null) {
            throw new IllegalArgumentException("Git 平台注册表不能为空");
        }
        this.taskTableRegistry = taskTableRegistry;
        this.gitPlatformRegistry = gitPlatformRegistry;
    }

    /**
     * 执行装配期校验。
     *
     * @return 校验结果
     */
    public ValidationResult validate() {
        List<String> errors = new ArrayList<>();
        List<String> degradations = new ArrayList<>();

        Optional<LoopTaskTablePort> taskTable = taskTableRegistry.deploymentDefault();
        if (taskTable.isEmpty()) {
            errors.add("闭环任务表端口（" + LoopTaskTablePort.PORT_ID
                    + "）未接入 —— 四条 Loop 之间没有交接介质，闭环不会推进");
        } else if (taskTableRegistry.deploymentDefaultDegraded()) {
            degradations.add("闭环任务表端口已降级为 "
                    + taskTableRegistry.deploymentDefaultDegradationReason().orElse("降级实现")
                    + "（实现 " + describeTable() + "）—— 状态存在内存中，进程退出即丢失");
        }

        Optional<GitPlatformPort> gitPlatform = gitPlatformRegistry.deploymentDefault();
        if (gitPlatform.isEmpty()) {
            errors.add("Git 平台端口（" + GitPlatformPort.PORT_ID
                    + "）未接入 —— 提单与提 MR 没有落点，闭环不会完成交付");
        } else if (gitPlatformRegistry.deploymentDefaultDegraded()) {
            degradations.add("Git 平台端口已降级为 "
                    + gitPlatformRegistry.deploymentDefaultDegradationReason().orElse("降级实现")
                    + "（实现 " + describeGitPlatform() + "）—— 提单只记录到本地，不会真正执行");
        }

        return new ValidationResult(errors.isEmpty(), errors, degradations);
    }
    /**
     * 校验并在失败时抛出异常 —— 供装配入口调用。
     *
     * @throws IllegalStateException 校验失败时抛出，消息列出全部错误
     */
    public void validateOrFail() {
        ValidationResult result = validate();
        if (!result.valid()) {
            throw new IllegalStateException(
                    "闭环装配校验失败:\n  - " + String.join("\n  - ", result.errors()));
        }
    }

    /**
     * 描述当前生效的任务表实现。
     *
     * @return 实现描述；未接入时返回「未接入」
     */
    private String describeTable() {
        return taskTableRegistry.deploymentDefaultImplementationId().orElse("未接入");
    }

    /**
     * 描述当前生效的 Git 平台实现。
     *
     * @return 实现描述；未接入时返回「未接入」
     */
    private String describeGitPlatform() {
        return gitPlatformRegistry.deploymentDefaultImplementationId().orElse("未接入");
    }
}
