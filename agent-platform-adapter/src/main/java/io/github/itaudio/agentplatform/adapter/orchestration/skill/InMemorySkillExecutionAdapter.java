package io.github.itaudio.agentplatform.adapter.orchestration.skill;

import io.github.itaudio.agentplatform.spec.PortImplementationIds;
import io.github.itaudio.agentplatform.spi.orchestration.SkillArgumentBinding;

import io.github.itaudio.agentplatform.spi.orchestration.SkillExecutionPort;
import io.github.itaudio.agentplatform.spi.orchestration.SkillExecutionRequest;
import io.github.itaudio.agentplatform.spi.orchestration.SkillExecutionResult;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import io.github.itaudio.agentplatform.spi.skill.SkillDescriptor;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 内存技能执行器 —— 第 6 层的<b>生产实现</b>。
 *
 * <p><b>它不是「测试替身」</b>：内存技能执行是真实的执行形态
 * （内嵌技能、演示环境、技能正文直接由平台提供），
 * 它与「文件 / Git / JDBC 技能来源」是同一端口下的两种实现，
 * 而不是「真/假」之分。
 *
 * <p><b>技能来源与执行形态的分工</b>：
 * 本实现负责「<b>执行</b>」——
 * 解析技能、绑定参数、执行、收回结果。
 * 技能从哪来是 {@code SkillRepository} 的职责。
 * 本实现接受一个「技能目录」作为已解析技能的可查集合，
 * 这正是「技能仓库已加载、平台开始执行」的交界处。
 *
 * <p><b>为什么参数绑定与执行分离</b>：
 * 绑定失败时<b>技能不执行</b>，
 * 且缺失的参数名被明确报告出来供调用方追问 ——
 * 合成一步就只剩「成功或失败」，追问无从下手。
 *
 * <p><b>超时是真的超时</b>：执行跑在独立线程上，
 * 超时后实现中断执行线程并返回超时结果。
 *
 * <p><b>零第三方依赖</b>：只用 JDK 类型与 spi 契约。
 */
public final class InMemorySkillExecutionAdapter implements SkillExecutionPort {

    /** 实现标识。 */
    public static final String IMPLEMENTATION_ID = PortImplementationIds.ORCHESTRATION_SKILL_IN_MEMORY;

    /** 端口标识。 */
    public static final String PORT_ID = SkillExecutionPort.PORT_ID;

    /** 执行线程池的核心线程数。 */
    public static final int CORE_POOL_SIZE = 4;

    /** 执行线程池的最大线程数。 */
    public static final int MAXIMUM_POOL_SIZE = 16;

    /** 执行线程池的等待队列容量 —— 有界，避免执行堆积吃满内存。 */
    public static final int QUEUE_CAPACITY = 64;

    /** 技能目录 —— 按复合标识索引的技能描述。 */
    private final Map<String, SkillDescriptor> skillCatalog;

    /** 每个技能所需的参数名 —— 按复合标识索引。 */
    private final Map<String, List<String>> requiredArguments;

    /** 执行线程池。 */
    private final ThreadPoolExecutor executor;

    /**
     * 以技能目录创建。
     *
     * @param skillCatalog 技能目录（键为技能复合标识）；不可为 {@code null}
     * @throws IllegalArgumentException 技能目录为 {@code null} 时抛出
     */
    public InMemorySkillExecutionAdapter(Map<String, SkillDescriptor> skillCatalog) {
        this(skillCatalog, Map.of());
    }

    /**
     * 以技能目录与参数要求创建。
     *
     * @param skillCatalog      技能目录（键为技能复合标识）；不可为 {@code null}
     * @param requiredArguments 每个技能所需的参数名（键为技能复合标识）；不可为 {@code null}
     * @throws IllegalArgumentException 任一参数为 {@code null} 时抛出
     */
    public InMemorySkillExecutionAdapter(
            Map<String, SkillDescriptor> skillCatalog,
            Map<String, List<String>> requiredArguments) {
        if (skillCatalog == null) {
            throw new IllegalArgumentException("技能目录不能为空");
        }
        if (requiredArguments == null) {
            throw new IllegalArgumentException("技能参数要求表不能为空");
        }
        this.skillCatalog = new LinkedHashMap<>(skillCatalog);
        this.requiredArguments = new LinkedHashMap<>(requiredArguments);
        this.executor = new ThreadPoolExecutor(
                CORE_POOL_SIZE,
                MAXIMUM_POOL_SIZE,
                0L,
                TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(QUEUE_CAPACITY),
                new SkillExecutionThreadFactory(),
                new ThreadPoolExecutor.AbortPolicy());
    }

    @Override
    public String id() {
        return IMPLEMENTATION_ID;
    }

    @Override
    public SkillDescriptor resolve(String skillCompositeId) {
        if (skillCompositeId == null || skillCompositeId.isBlank()) {
            throw new IllegalArgumentException("技能复合标识不能为空");
        }
        SkillDescriptor descriptor = skillCatalog.get(skillCompositeId.trim());
        if (descriptor == null) {
            throw new SkillExecutionPort.SkillExecutionException(
                    "技能 " + skillCompositeId + " 不存在 —— 可用技能: " + skillCatalog.keySet());
        }
        return descriptor;
    }

    @Override
    public SkillArgumentBinding bindArguments(
            String skillCompositeId, Map<String, Object> arguments) {
        if (skillCompositeId == null || skillCompositeId.isBlank()) {
            throw new IllegalArgumentException("技能复合标识不能为空");
        }
        String normalizedId = skillCompositeId.trim();
        if (!skillCatalog.containsKey(normalizedId)) {
            throw new SkillExecutionPort.SkillExecutionException(
                    "技能 " + normalizedId + " 不存在 —— 可用技能: " + skillCatalog.keySet());
        }
        List<String> required = requiredArguments.getOrDefault(normalizedId, List.of());
        Map<String, Object> provided = arguments == null ? Map.of() : arguments;

        List<String> bound = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        for (String requiredName : required) {
            if (provided.containsKey(requiredName)) {
                bound.add(requiredName);
            } else {
                missing.add(requiredName);
            }
        }
        return new SkillArgumentBinding(normalizedId, bound, missing);
    }

    @Override
    public SkillExecutionResult execute(SkillExecutionRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("技能执行请求不能为空");
        }
        SkillDescriptor descriptor = resolve(request.skillCompositeId());
        SkillArgumentBinding binding =
                bindArguments(request.skillCompositeId(), request.arguments());
        if (!binding.isComplete()) {
            throw new SkillExecutionPort.SkillExecutionException(
                    "技能 " + descriptor.compositeId() + " 缺少必填参数: "
                            + binding.missingArguments());
        }

        FutureTask<String> task = new FutureTask<>(
                () -> render(descriptor, request.arguments()));
        executor.execute(task);
        try {
            String output = task.get(request.timeout().toMillis(), TimeUnit.MILLISECONDS);
            return SkillExecutionResult.completed(descriptor.compositeId(), output);
        } catch (TimeoutException timeout) {
            task.cancel(true);
            return SkillExecutionResult.timedOut(descriptor.compositeId());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            task.cancel(true);
            throw new SkillExecutionPort.SkillExecutionException(
                    "等待技能 " + descriptor.compositeId() + " 执行完成时被中断",
                    interrupted);
        } catch (ExecutionException failure) {
            Throwable cause = failure.getCause() == null ? failure : failure.getCause();
            throw new SkillExecutionPort.SkillExecutionException(
                    "技能 " + descriptor.compositeId() + " 执行失败: " + cause.getMessage(),
                    cause);
        }
    }

    @Override
    public PortCapability capability() {
        return new PortCapability(Map.of(
                DEGRADED, "false",
                SUPPORTS_SANDBOX, "false"));
    }

    /**
     * 关闭执行器 —— 释放线程池。
     */
    public void close() {
        executor.shutdownNow();
    }

    /**
     * 渲染技能输出 —— 把技能正文与调用参数合成结果文本。
     *
     * <p><b>为什么是「渲染」而不是「真的跑」</b>：
     * 本实现承载的是「技能正文由平台提供、参数由调用方给定」这一形态。
     * 真正的技能执行（脚本、命令、远程调用）由各来源对应的实现承担 ——
     * 端口只约束<b>编排语义</b>（解析、绑定、执行、超时、结果），
     * 不约束「技能内部做什么」。
     *
     * @param descriptor 技能描述
     * @param arguments  调用参数
     * @return 输出文本
     */
    private static String render(SkillDescriptor descriptor, Map<String, Object> arguments) {
        StringBuilder rendered = new StringBuilder(descriptor.content());
        if (arguments != null && !arguments.isEmpty()) {
            rendered.append("\n");
            arguments.forEach((name, value) ->
                    rendered.append(name).append('=').append(value).append('\n'));
        }
        return rendered.toString().strip();
    }

    /**
     * 技能执行线程工厂 —— 给线程起可诊断的名字。
     */
    private static final class SkillExecutionThreadFactory implements ThreadFactory {

        /** 线程序号。 */
        private final AtomicInteger threadSequence = new AtomicInteger();

        @Override
        public Thread newThread(Runnable runnable) {
            Thread thread = new Thread(
                    runnable, "skill-exec-" + threadSequence.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        }
    }
}
