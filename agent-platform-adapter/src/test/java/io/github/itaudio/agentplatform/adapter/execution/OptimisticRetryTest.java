package io.github.itaudio.agentplatform.adapter.execution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.spi.execution.store.RevisionConflictException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 乐观锁重试的规则守卫。
 *
 * <p>守的是「冲突后重新加载」：如果实现拿旧对象重放，
 * 就会把并发方的修改覆盖掉，而测试必须能抓住这一点。
 */
class OptimisticRetryTest {

    @Test
    @DisplayName("冲突后重新加载并最终成功")
    void retriesAfterConflictAndSucceeds() {
        AtomicInteger loads = new AtomicInteger();
        AtomicInteger conflictsLeft = new AtomicInteger(2);
        OptimisticRetry retry = new OptimisticRetry(5, Duration.ZERO);

        String result = retry.execute(
                () -> "state-" + loads.incrementAndGet(),
                (state, attempt) -> {
                    if (conflictsLeft.getAndDecrement() > 0) {
                        throw new RevisionConflictException("id-1", 1L, 2L);
                    }
                    return state;
                });

        assertThat(result).isEqualTo("state-3");
        assertThat(loads.get()).as("每轮都重新加载").isEqualTo(3);
    }

    @Test
    @DisplayName("达到上限仍冲突则放弃并如实报错")
    void givesUpAfterMaxAttempts() {
        List<String> seenStates = new ArrayList<>();
        OptimisticRetry retry = new OptimisticRetry(3, Duration.ZERO);

        assertThatThrownBy(() -> retry.execute(
                () -> "state-" + (seenStates.size() + 1),
                (state, attempt) -> {
                    seenStates.add(state);
                    throw new RevisionConflictException("id-1", 1L, 2L);
                }))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("上限");

        assertThat(seenStates).containsExactly("state-1", "state-2", "state-3");
    }

    @Test
    @DisplayName("非冲突异常直接抛出，不被吞掉重试")
    void otherFailuresAreNotRetried() {
        AtomicInteger loads = new AtomicInteger();
        OptimisticRetry retry = new OptimisticRetry(5, Duration.ZERO);

        assertThatThrownBy(() -> retry.execute(
                () -> "state-" + loads.incrementAndGet(),
                (state, attempt) -> {
                    throw new IllegalArgumentException("参数非法");
                }))
                .isInstanceOf(IllegalArgumentException.class);

        assertThat(loads.get()).as("只尝试一次").isEqualTo(1);
    }

    @Test
    @DisplayName("非法参数被拒绝")
    void invalidArgumentsAreRejected() {
        assertThatThrownBy(() -> new OptimisticRetry(0, Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new OptimisticRetry(1, null))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
