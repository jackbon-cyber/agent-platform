package io.github.itaudio.agentplatform.adapter.execution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.adapter.execution.memory.InMemoryExecutionStore;
import io.github.itaudio.agentplatform.adapter.execution.memory.InMemoryExecutionUnitAdapter;
import io.github.itaudio.agentplatform.spi.execution.ToolCallRecord;
import io.github.itaudio.agentplatform.spi.execution.ToolCallResolution;
import io.github.itaudio.agentplatform.spi.execution.ToolCallStatus;
import io.github.itaudio.agentplatform.spi.execution.ToolInvocation;
import io.github.itaudio.agentplatform.spi.execution.ToolInvocationException;
import io.github.itaudio.agentplatform.spi.execution.ToolTimeoutException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 副作用安全的规则守卫。
 *
 * <p>这里断言的每一条都对应一种真实事故：
 * 重复发信、超时后重放导致重复扣费、把「查不到」当成「没发生」。
 */
class SideEffectSafetyTest {

    /** 固定时钟。 */
    private static final Clock CLOCK =
            Clock.fixed(Instant.parse("2026-12-14T00:00:00Z"), ZoneOffset.UTC);

    /** 执行上下文。 */
    private static final ExecutionContext CONTEXT =
            new ExecutionContext("tenant-1", "session-1", "ins-1");

    /** 调用请求。 */
    private static final ToolInvocation INVOCATION =
            new ToolInvocation("step-1", "tool-email", "{\"to\":\"boss\"}", null);

    /** 流水标识生成：同一步骤恒定。 */
    private static final java.util.function.Function<String, String> RECORD_ID =
            key -> "rec-" + Integer.toHexString(key.hashCode());

    @Test
    @DisplayName("重复请求不产生第二次副作用")
    void duplicateRequestDoesNotInvokeTwice() {
        IdempotentInvocation boundary = boundary();
        AtomicInteger realCalls = new AtomicInteger();

        ToolCallRecord first = boundary.invoke(CONTEXT, INVOCATION, invocation -> {
            realCalls.incrementAndGet();
            return "{\"sent\":true}";
        }, RECORD_ID);
        ToolCallRecord second = boundary.invoke(CONTEXT, INVOCATION, invocation -> {
            realCalls.incrementAndGet();
            return "{\"sent\":true}";
        }, RECORD_ID);

        assertThat(realCalls.get()).as("外部工具只被真实调用一次").isEqualTo(1);
        assertThat(second.recordId()).isEqualTo(first.recordId());
        assertThat(second.idempotencyKey()).isEqualTo(first.idempotencyKey());
        assertThat(second.status()).isEqualTo(ToolCallStatus.SUCCESS);
    }

    @Test
    @DisplayName("并发提交同一步骤也只真实调用一次")
    void concurrentRequestsInvokeOnce() throws Exception {
        IdempotentInvocation boundary = boundary();
        AtomicInteger realCalls = new AtomicInteger();
        int threads = 8;
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            for (int index = 0; index < threads; index++) {
                pool.submit(() -> {
                    try {
                        start.await();
                        boundary.invoke(CONTEXT, INVOCATION, invocation -> {
                            realCalls.incrementAndGet();
                            return "{\"sent\":true}";
                        }, RECORD_ID);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    } finally {
                        done.countDown();
                    }
                });
            }
            start.countDown();
            assertThat(done.await(10, TimeUnit.SECONDS)).isTrue();
        } finally {
            pool.shutdownNow();
        }

        assertThat(realCalls.get()).as("并发下外部副作用仍只发生一次").isEqualTo(1);
        assertThat(executionStore().findCallByIdempotencyKey(
                ToolCallRecord.idempotencyKeyOf(
                        "tenant-1", "session-1", "ins-1", "step-1", "tool-email")))
                .as("只产生一条流水")
                .isPresent();
    }

    /**
     * 当前存储。
     *
     * @return 存储
     */
    private InMemoryExecutionStore executionStore() {
        return currentStore;
    }

    @Test
    @DisplayName("超时记为未知，而不是失败")
    void timeoutBecomesUnknown() {
        IdempotentInvocation boundary = boundary();

        ToolCallRecord record = boundary.invoke(CONTEXT, INVOCATION, invocation -> {
            throw new ToolTimeoutException("tool-email", "等待答复超时", null);
        }, RECORD_ID);

        assertThat(record.status()).isEqualTo(ToolCallStatus.UNKNOWN);
        assertThat(record.status().allowsAutomaticReplay())
                .as("未知态绝不允许自动重放")
                .isFalse();
    }

    @Test
    @DisplayName("明确失败记为失败，且允许重试")
    void explicitFailureIsMarkedFailed() {
        IdempotentInvocation boundary = boundary();

        ToolCallRecord record = boundary.invoke(CONTEXT, INVOCATION, invocation -> {
            throw new ToolInvocationException("tool-email", "参数非法", null);
        }, RECORD_ID);

        assertThat(record.status()).isEqualTo(ToolCallStatus.FAILED);
        assertThat(record.status().allowsAutomaticReplay()).isTrue();
    }

    @Test
    @DisplayName("查证确认已发生 → 记成功，不再重放")
    void probeConfirmedExecutedMarksSuccess() {
        UnknownCallResolver resolver = resolverFor(timeoutRecord());

        ToolCallResolution resolution = resolver.resolve(
                "rec-x", record -> ToolCallResolution.CONFIRMED_EXECUTED);

        assertThat(resolution).isEqualTo(ToolCallResolution.CONFIRMED_EXECUTED);
        assertThat(resolution.allowsNewAttempt()).isFalse();
        assertThat(executionStore().findCall("rec-x"))
                .get()
                .extracting(ToolCallRecord::status)
                .isEqualTo(ToolCallStatus.SUCCESS);
    }

    @Test
    @DisplayName("查证无法确定 → 转人工，且不得再试")
    void probeUnverifiableGoesToHuman() {
        UnknownCallResolver resolver = resolverFor(timeoutRecord());

        ToolCallResolution resolution = resolver.resolve(
                "rec-x", record -> ToolCallResolution.UNVERIFIABLE);

        assertThat(resolution.requiresHumanDecision()).isTrue();
        assertThat(resolution.allowsNewAttempt()).isFalse();
        assertThat(executionStore().findCall("rec-x"))
                .get()
                .extracting(ToolCallRecord::status)
                .isEqualTo(ToolCallStatus.PENDING_APPROVAL);
    }

    @Test
    @DisplayName("已成功的调用不需要查证")
    void successfulCallNeedsNoProbe() {
        UnknownCallResolver resolver = resolverFor(successRecord());

        assertThatThrownBy(() -> resolver.resolve(
                "rec-ok", record -> ToolCallResolution.CONFIRMED_EXECUTED))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("未知");
    }

    // ---- 辅助 -----------------------------------------------------------------------

    /** 当前测试使用的存储。 */
    private InMemoryExecutionStore currentStore;

    /**
     * 构造幂等边界。
     *
     * @return 边界
     */
    private IdempotentInvocation boundary() {
        currentStore = new InMemoryExecutionStore("tenant-1");
        return new IdempotentInvocation(
                new InMemoryExecutionUnitAdapter(currentStore), CLOCK);
    }

    /**
     * 在存储里放一条未知态流水。
     *
     * @return 流水标识
     */
    private String timeoutRecord() {
        boundary();
        ToolCallRecord record = new ToolCallRecord(
                "rec-x", "tenant-1", "session-1", "ins-1", "step-1", "tool-email", 1,
                "{}", null, ToolCallStatus.UNKNOWN, null, 0L,
                Instant.parse("2026-12-14T00:00:00Z"), Instant.parse("2026-12-14T00:00:00Z"));
        currentStore.createCall(record);
        return record.recordId();
    }

    /**
     * 在存储里放一条成功态流水。
     *
     * @return 流水标识
     */
    private String successRecord() {
        boundary();
        ToolCallRecord record = new ToolCallRecord(
                "rec-ok", "tenant-1", "session-1", "ins-1", "step-2", "tool-email", 1,
                "{}", "{}", ToolCallStatus.SUCCESS, null, 0L,
                Instant.parse("2026-12-14T00:00:00Z"), Instant.parse("2026-12-14T00:00:00Z"));
        currentStore.createCall(record);
        return record.recordId();
    }

    /**
     * 构造处置器。
     *
     * @param ignored 前置准备结果
     * @return 处置器
     */
    private UnknownCallResolver resolverFor(String ignored) {
        return new UnknownCallResolver(currentStore, CLOCK);
    }
}
