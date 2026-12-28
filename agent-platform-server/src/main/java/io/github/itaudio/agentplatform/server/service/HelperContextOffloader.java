package io.github.itaudio.agentplatform.server.service;

import io.github.itaudio.agentplatform.core.capability.sandbox.SandboxCapability;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxIsolationKey;
import io.github.itaudio.agentplatform.spi.inbound.HelperOffloadResult;
import io.github.itaudio.agentplatform.spi.orchestration.SubAgentExecutionRequest;
import io.github.itaudio.agentplatform.spi.orchestration.SubAgentExecutionResult;
import io.github.itaudio.agentplatform.spi.orchestration.SubAgentExecutorPort;
import io.github.itaudio.agentplatform.spi.orchestration.SubAgentTaskHandle;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Function;

/**
 * Helper 上下文卸载器 —— 主 Agent 把重活交给 Helper，只拿回简短报告与文件引用。
 *
 * <p><b>为什么是独立服务</b>：卸载的是<b>上下文</b>，不是任务编排本身。
 * 既有的 {@link SubAgentExecutorPort} 负责派发 / 等待 / 取消，
 * 本类只负责三件事：
 * <ol>
 *   <li>把大输出写入外置载荷存储（沙箱文件或制品），得到可回溯引用；</li>
 *   <li>把 Helper 的原始输出<b>压缩为简短结论</b>，避免全文回流主上下文；</li>
 *   <li>把外置引用与结论组成 {@link HelperOffloadResult} 交还主 Agent。</li>
 * </ol>
 *
 * <p><b>为什么由调用方提供摘要与落盘函数</b>：
 * 摘要需要领域判断（网页审阅 vs 代码修改），落盘需要具体沙箱会话；
 * 把它们做成函数注入，卸载策略得以复用在任意 Helper 类型上，
 * 而不在平台层堆 {@code if (type == X)} 分支。
 */
public final class HelperContextOffloader {

    /** 默认摘要长度上限 —— 超出部分必须外置。 */
    public static final int DEFAULT_SUMMARY_MAX_LENGTH = 400;

    /** 默认沙箱标识 —— 调用方未指定时使用。 */
    public static final String DEFAULT_SANDBOX_ID = "desktop";

    /** 外置载荷文件名前缀 —— 避免与用户文件撞名。 */
    public static final String PAYLOAD_FILE_PREFIX = "/helper-output/";

    /** 外置载荷写入器 —— 接收大输出并返回可定位的文件引用。 */
    @FunctionalInterface
    public interface PayloadWriter {

        /**
         * 把完整载荷写入外置存储。
         *
         * @param helperOutput Helper 原始输出
         * @param taskId       子任务标识
         * @return 可定位的文件路径或引用；不可为空白
         */
        String write(String helperOutput, String taskId);
    }

    /** 子智能体执行端口。 */
    private final SubAgentExecutorPort executor;

    /** 摘要提取器 —— 默认取首行并截断，业务方可替换为结构化摘要。 */
    private final Function<String, String> summarizer;

    /** 摘要长度上限。 */
    private final int summaryMaxLength;

    /**
     * 构造卸载器（使用默认摘要策略）。
     *
     * @param executor 子智能体执行端口；不可为 {@code null}
     */
    public HelperContextOffloader(SubAgentExecutorPort executor) {
        this(executor, HelperContextOffloader::defaultSummary, DEFAULT_SUMMARY_MAX_LENGTH);
    }

    /**
     * 构造卸载器（可指定摘要策略）。
     *
     * @param executor         子智能体执行端口；不可为 {@code null}
     * @param summarizer       摘要提取器；不可为 {@code null}
     * @param summaryMaxLength 摘要长度上限；必须为正
     */
    public HelperContextOffloader(
            SubAgentExecutorPort executor,
            Function<String, String> summarizer,
            int summaryMaxLength) {
        if (executor == null) {
            throw new IllegalArgumentException("子智能体执行端口不能为空");
        }
        if (summarizer == null) {
            throw new IllegalArgumentException("摘要提取器不能为空");
        }
        if (summaryMaxLength <= 0) {
            throw new IllegalArgumentException("摘要长度上限必须为正数: " + summaryMaxLength);
        }
        this.executor = executor;
        this.summarizer = summarizer;
        this.summaryMaxLength = summaryMaxLength;
    }

    /**
     * 派发一个 Helper 任务，把大输出写入沙箱文件，只回传简短结论与文件引用。
     *
     * <p><b>沙箱外置是默认路径</b>：Helper 的大输出与截图留在隔离工作区内，
     * 主上下文只看到路径引用；调用方需要细节时再按引用读取。
     *
     * @param subAgentName Helper 名称；不可为空白
     * @param instruction  交付给 Helper 的完整任务描述；不可为空白
     * @param context      传给 Helper 的附加上下文
     * @param timeout      等待超时；必须为正
     * @param sandbox      沙箱能力；不可为 {@code null}
     * @param sessionId    会话标识；不可为空白
     * @param sandboxId    沙箱标识；缺省使用 {@link #DEFAULT_SANDBOX_ID}
     * @return 主上下文可见的卸载结果
     */
    public HelperOffloadResult offloadToSandbox(
            String subAgentName,
            String instruction,
            Map<String, Object> context,
            Duration timeout,
            SandboxCapability sandbox,
            String sessionId,
            String sandboxId) {
        if (sandbox == null) {
            throw new IllegalArgumentException("沙箱能力不能为空");
        }
        String effectiveSandboxId = sandboxId == null || sandboxId.isBlank()
                ? DEFAULT_SANDBOX_ID : sandboxId;
        String key = sessionId + "/" + effectiveSandboxId;
        return offload(subAgentName, instruction, context, timeout, (output, taskId) -> {
            String filePath = PAYLOAD_FILE_PREFIX + key.replace('/', '_') + "-" + taskId + ".txt";
            writeToSandbox(sandbox, sessionId, effectiveSandboxId, filePath, output, taskId);
            return "sandbox:" + filePath;
        });
    }

    /**
     * 派发一个 Helper 任务并卸载其大输出。
     *
     * <p><b>分两步回收</b>：先 {@code dispatch} 拿到任务标识，再 {@code awaitResult}，
     * 于是超时时可以据标识 {@code cancel}，而不是让 Helper 在后台继续消耗资源。
     *
     * @param subAgentName   Helper 名称；不可为空白
     * @param instruction    交付给 Helper 的完整任务描述；不可为空白
     * @param context        传给 Helper 的附加上下文
     * @param timeout        等待超时；必须为正
     * @param payloadWriter  大输出落盘函数；不可为 {@code null}
     * @return 主上下文可见的卸载结果
     */
    public HelperOffloadResult offload(
            String subAgentName,
            String instruction,
            Map<String, Object> context,
            Duration timeout,
            PayloadWriter payloadWriter) {
        if (payloadWriter == null) {
            throw new IllegalArgumentException("外置载荷写入器不能为空");
        }
        SubAgentExecutionRequest request =
                new SubAgentExecutionRequest(subAgentName, instruction, context, timeout);
        SubAgentTaskHandle handle = executor.dispatch(request);
        String taskId = handle.taskId();
        SubAgentExecutionResult result = executor.awaitResult(taskId, timeout);
        if (result.timedOut()) {
            executor.cancel(taskId);
            return new HelperOffloadResult(subAgentName, "Helper 任务超时，未产生可用结论",
                    Map.of(), true, Map.of("taskId", taskId));
        }
        String output = result.output() == null ? "" : result.output();
        String summary = summarizer.apply(output);
        Map<String, String> refs = new LinkedHashMap<>();
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("taskId", taskId);
        if (summary.length() > summaryMaxLength) {
            // 摘要仍过长 → 整段外置，主上下文只留引用与长度提示。
            String ref = payloadWriter.write(output, taskId);
            refs.put(taskId, ref);
            summary = "Helper 输出已外置，请按引用读取（摘要过长）";
        } else if (output.length() > summaryMaxLength) {
            // 短结论 + 完整输出引用：既可直接理解结论，也能按需回溯细节。
            String ref = payloadWriter.write(output, taskId);
            refs.put(taskId, ref);
        }
        return new HelperOffloadResult(
                subAgentName, summary, refs, false, metadata);
    }

    /**
     * 把 Helper 的完整输出以文件形式写入沙箱。
     *
     * <p>命令经单引号转义后传递，避免输出中的引号或反斜杠越出命令参数。
     * 沙箱自身仍以白名单、会话隔离与租约互斥兜底。
     *
     * @param sandbox     沙箱能力
     * @param sessionId   会话标识
     * @param sandboxId   沙箱标识
     * @param filePath    目标文件路径
     * @param output      Helper 原始输出
     * @param taskId      子任务标识（作为执行持有者）
     */
    private static void writeToSandbox(
            SandboxCapability sandbox,
            String sessionId,
            String sandboxId,
            String filePath,
            String output,
            String taskId) {
        String command = "printf '%s' " + shellQuote(output) + " > " + shellQuote(filePath);
        java.util.Set<String> allowed = sandbox.policy().imageWhitelist();
        if (allowed.isEmpty()) {
            throw new IllegalStateException("沙箱镜像白名单为空，无法写入 Helper 外置载荷");
        }
        SandboxIsolationKey key = new SandboxIsolationKey(sessionId, sandboxId);
        if (!sandbox.instances().containsKey(key)
                && !sandbox.suspendedSandboxes().contains(key)) {
            sandbox.createSandbox(sessionId, sandboxId, allowed.iterator().next());
        }
        sandbox.execute(sessionId, sandboxId, command, "helper-offload-" + taskId);
    }

    /**
     * POSIX shell 单引号转义 —— 防止 Helper 输出里的引号逃逸为命令。
     *
     * @param value 原文
     * @return 单引号包裹的安全字面量
     */
    private static String shellQuote(String value) {
        return "'" + value.replace("'", "'\"'\"'") + "'";
    }

    /**
     * 默认摘要策略：取首行并截断至上限，标注被省略的长度。
     *
     * @param output Helper 原始输出
     * @return 简短结论
     */
    private static String defaultSummary(String output) {
        String trimmed = output == null ? "" : output.trim();
        int firstLine = trimmed.indexOf('\n');
        String first = firstLine < 0 ? trimmed : trimmed.substring(0, firstLine);
        if (first.length() <= DEFAULT_SUMMARY_MAX_LENGTH) {
            return first;
        }
        return first.substring(0, DEFAULT_SUMMARY_MAX_LENGTH) + "…";
    }
}
