package io.github.itaudio.agentplatform.adapter.execution;

import io.github.itaudio.agentplatform.spi.execution.ExecutionUnitPort.RegisterCallCommand;
import io.github.itaudio.agentplatform.spi.execution.ToolCallRecord;
import io.github.itaudio.agentplatform.spi.execution.ToolCallStatus;
import io.github.itaudio.agentplatform.spi.execution.ToolInvocation;
import io.github.itaudio.agentplatform.spi.execution.ToolInvocationException;
import io.github.itaudio.agentplatform.spi.execution.ToolInvoker;
import io.github.itaudio.agentplatform.spi.execution.ToolTimeoutException;
import java.time.Clock;
import java.time.Instant;

/**
 * 幂等调用边界 —— 保证同一逻辑步骤的外部副作用<b>至多发生一次</b>。
 *
 * <p><b>顺序是「先记账，再调用」</b>：
 * 如果先调用后记账，进程在两步之间崩溃就会丢掉「动作可能已经发生」的事实，
 * 恢复时只能盲猜。先记账则最坏结果是「记了一笔但没做完」，
 * 那是一条可以被查证与收尾的明确事实。
 *
 * <p><b>重复请求返回既有记录，不再真实调用</b>：
 * 队列重投、Worker 重启、人工重试都会走到这里，
 * 它们必须命中同一条流水而不是产生第二次副作用。
 *
 * <p><b>超时归为未知，不归为失败</b>：
 * 超时意味着请求可能已经到达对方，重放就是赌它没到。
 */
public final class IdempotentInvocation {

    /** 执行单元（提供记账）。 */
    private final AbstractExecutionUnit executionUnit;

    /** 时钟。 */
    private final Clock clock;

    /**
     * 幂等键 → 登记锁。
     *
     * <p>按幂等键分段：不同逻辑步骤互不阻塞，同一步骤严格串行。
     * 键的数量随执行的步骤增长，因此用无界映射而不是固定大小的锁数组 ——
     * 固定数组会让不同步骤假共享同一把锁，退化为全局锁。
     */
    private final java.util.concurrent.ConcurrentHashMap<String, Object> registrationLocks =
            new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * 构造幂等边界。
     *
     * @param executionUnit 执行单元；不可为 {@code null}
     * @param clock         时钟；不可为 {@code null}
     */
    public IdempotentInvocation(AbstractExecutionUnit executionUnit, Clock clock) {
        if (executionUnit == null) {
            throw new IllegalArgumentException("执行单元不能为空");
        }
        if (clock == null) {
            throw new IllegalArgumentException("时钟不能为空");
        }
        this.executionUnit = executionUnit;
        this.clock = clock;
    }

    /**
     * 以幂等键为界执行一次调用。
     *
     * <p><b>并发正确性来自「登记即独占」</b>：
     * 不是「先查再插」，而是在同一个临界区里完成「查 → 插」，
     * 且只有<b>真正插入了流水</b>的那一个线程才放行真实调用。
     * 若只做「先查后插」，两个线程可以同时查到「不存在」，然后各自真实调用一次 ——
     * 那正是重复副作用的来源。
     *
     * @param context      执行上下文（租户、会话、指令）
     * @param invocation   调用请求
     * @param invoker      真实调用
     * @param recordIdFor  按幂等键生成流水标识（同一步骤恒定）
     * @return 调用流水（既有或新建）
     */
    public ToolCallRecord invoke(
            ExecutionContext context,
            ToolInvocation invocation,
            ToolInvoker invoker,
            java.util.function.Function<String, String> recordIdFor) {
        String idempotencyKey = ToolCallRecord.idempotencyKeyOf(
                context.tenantId(), context.sessionId(), context.instructionId(),
                invocation.stepId(), invocation.toolId());

        // 「查 → 插」在同一个临界区内完成：拿到锁的线程才可能成为唯一登记者。
        ToolCallRecord claimed;
        boolean claimedByMe;
        synchronized (registrationLock(idempotencyKey)) {
            java.util.Optional<ToolCallRecord> existing =
                    executionUnit.store().findCallByIdempotencyKey(idempotencyKey);
            if (existing.isPresent()) {
                claimed = existing.get();
                claimedByMe = false;
            } else {
                claimed = executionUnit.registerCall(new RegisterCallCommand(
                        recordIdFor.apply(idempotencyKey), context.tenantId(), context.sessionId(),
                        context.instructionId(), invocation.stepId(), invocation.toolId(),
                        invocation.inputArgs(), invocation.deadlineAt(), Instant.now(clock)));
                // 登记返回 RUNNING 才说明本次是首次登记。
                claimedByMe = claimed.status() == ToolCallStatus.RUNNING;
            }
        }

        if (!claimedByMe) {
            // 并发的同一步骤：它的结果就是本次的结果，绝不再次真实调用。
            return claimed;
        }

        try {
            String output = invoker.invoke(invocation);
            return executionUnit.completeCall(
                    claimed.recordId(), ToolCallStatus.SUCCESS, output, Instant.now(clock));
        } catch (ToolTimeoutException timeout) {
            // 超时 ≠ 失败：外部动作可能已发生，记为未知，禁止自动重放。
            return executionUnit.completeCall(
                    claimed.recordId(), ToolCallStatus.UNKNOWN,
                    errorJson(timeout), Instant.now(clock));
        } catch (ToolInvocationException failure) {
            // 可确认失败：允许按策略重试（重试仍走同一幂等键）。
            return executionUnit.completeCall(
                    claimed.recordId(), ToolCallStatus.FAILED,
                    errorJson(failure), Instant.now(clock));
        }
    }

    /**
     * 取幂等键对应的登记锁。
     *
     * <p><b>按幂等键分段</b>而不是全局一把锁：
     * 不同的逻辑步骤互不阻塞，同一逻辑步骤严格串行。
     *
     * @param idempotencyKey 幂等键
     * @return 锁对象
     */
    private Object registrationLock(String idempotencyKey) {
        return registrationLocks.computeIfAbsent(idempotencyKey, ignored -> new Object());
    }

    /**
     * 把异常转成可审计的 JSON 载荷（不引入 JSON 库）。
     *
     * @param throwable 异常
     * @return JSON 文本
     */
    private static String errorJson(Throwable throwable) {
        String message = throwable.getMessage() == null
                ? throwable.getClass().getSimpleName() : throwable.getMessage();
        return "{\"error\":" + AbstractExecutionUnit.quote(message) + "}";
    }
}
