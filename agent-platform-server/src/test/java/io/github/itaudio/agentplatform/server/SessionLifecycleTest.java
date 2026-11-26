package io.github.itaudio.agentplatform.server;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.runtime.session.SessionBusyException;
import io.github.itaudio.agentplatform.runtime.session.SessionEventStream;
import io.github.itaudio.agentplatform.runtime.session.SessionManager;
import io.github.itaudio.agentplatform.runtime.session.SessionTerminatedException;
import io.github.itaudio.agentplatform.runtime.store.InMemoryAgentSessionStore;
import io.github.itaudio.agentplatform.runtime.store.InMemorySessionEventStore;
import io.github.itaudio.agentplatform.runtime.tenant.TenantFilter;
import io.github.itaudio.agentplatform.spi.governance.AgentSession;
import io.github.itaudio.agentplatform.spi.governance.SessionEvent;
import io.github.itaudio.agentplatform.spi.governance.SessionEventType;
import io.github.itaudio.agentplatform.spi.governance.SessionState;
import io.github.itaudio.agentplatform.spi.governance.TenantResolver;
import java.time.Clock;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 会话生命周期与并发控制的验证 —— 9.6 / 9.7。
 */
class SessionLifecycleTest {

    /** 会话管理器。 */
    private SessionManager sessionManager;

    /** 事件流。 */
    private SessionEventStream eventStream;

    /** 构造测试夹具。 */
    @BeforeEach
    void setUp() {
        TenantResolver resolver = new TenantResolver() {
            @Override
            public String currentTenant() {
                return "tenant-a";
            }
        };
        TenantFilter tenantFilter = new TenantFilter(resolver);
        eventStream = new SessionEventStream(256);
        sessionManager = new SessionManager(
                new InMemoryAgentSessionStore(tenantFilter),
                new InMemorySessionEventStore(tenantFilter),
                eventStream,
                () -> "session-" + System.nanoTime(),
                resolver, Clock.systemUTC(), 2_000L);
    }

    @Test
    @DisplayName("9.6 创建会话并记录事件")
    void creatingASessionRecordsAnEvent() {
        AgentSession session = sessionManager.create("customer-service", "1.0.0", "user-1");

        assertThat(session.sessionId()).isNotBlank();
        assertThat(session.state()).isEqualTo(SessionState.ACTIVE);
        assertThat(session.agentName()).isEqualTo("customer-service");
        assertThat(session.version()).isEqualTo("1.0.0");
        assertThat(sessionManager.events(session.sessionId()))
                .extracting(SessionEvent::type)
                .containsExactly(SessionEventType.SESSION_CREATED);
    }

    @Test
    @DisplayName("9.6 续用会话保留此前上下文与事件，并追加新记录")
    void resumingKeepsPreviousEventsAndAppendsNewOnes() {
        AgentSession session = sessionManager.create("customer-service", "1.0.0", "user-1");
        sessionManager.record(session, SessionEventType.INPUT_RECEIVED, "第一轮输入");

        AgentSession resumed = sessionManager.resume(session.sessionId());

        assertThat(resumed.sessionId()).isEqualTo(session.sessionId());
        List<SessionEvent> events = sessionManager.events(session.sessionId());
        assertThat(events)
                .as("此前的事件原样保留，且本次新增记录可查")
                .extracting(SessionEvent::type)
                .containsExactly(
                        SessionEventType.SESSION_CREATED,
                        SessionEventType.INPUT_RECEIVED,
                        SessionEventType.SESSION_RESUMED);
        assertThat(events)
                .extracting(SessionEvent::sequence)
                .as("事件序号单调递增")
                .containsExactly(1L, 2L, 3L);
    }

    @Test
    @DisplayName("9.6 终止后拒绝新输入，且状态保持为已终止")
    void terminatedSessionRejectsNewInputAndStaysTerminated() {
        AgentSession session = sessionManager.create("customer-service", "1.0.0", "user-1");
        sessionManager.terminate(session.sessionId());

        assertThatThrownBy(() -> sessionManager.resume(session.sessionId()))
                .as("终止后拒绝新输入，且错误可区分")
                .isInstanceOf(SessionTerminatedException.class)
                .hasMessageContaining("已终止");
        assertThatThrownBy(() -> sessionManager.withTurn(session.sessionId(), () -> "x"))
                .isInstanceOf(SessionTerminatedException.class);
        assertThat(sessionManager.find(session.sessionId()).orElseThrow().state())
                .as("会话状态保持为已终止")
                .isEqualTo(SessionState.TERMINATED);
    }

    @Test
    @DisplayName("9.6 终止事件被记录")
    void terminationIsRecordedAsAnEvent() {
        AgentSession session = sessionManager.create("customer-service", "1.0.0", "user-1");
        sessionManager.terminate(session.sessionId());

        assertThat(sessionManager.events(session.sessionId()))
                .extracting(SessionEvent::type)
                .contains(SessionEventType.SESSION_TERMINATED);
    }

    @Test
    @DisplayName("9.7 同一会话的并发请求被串行化，会话状态不出现错乱")
    void concurrentRequestsOnTheSameSessionAreSerialized() throws Exception {
        AgentSession session = sessionManager.create("customer-service", "1.0.0", "user-1");
        int threads = 8;
        int incrementsPerThread = 25;

        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        AtomicInteger concurrentPeak = new AtomicInteger();
        AtomicInteger activeNow = new AtomicInteger();
        AtomicReference<Throwable> failure = new AtomicReference<>();

        for (int index = 0; index < threads; index++) {
            Thread worker = new Thread(() -> {
                try {
                    start.await();
                    for (int step = 0; step < incrementsPerThread; step++) {
                        sessionManager.withTurn(session.sessionId(), () -> {
                            int now = activeNow.incrementAndGet();
                            concurrentPeak.accumulateAndGet(now, Math::max);
                            try {
                                Thread.sleep(1);
                            } catch (InterruptedException exception) {
                                Thread.currentThread().interrupt();
                            }
                            activeNow.decrementAndGet();
                            return null;
                        });
                    }
                } catch (Throwable throwable) {
                    failure.compareAndSet(null, throwable);
                } finally {
                    done.countDown();
                }
            });
            worker.start();
        }
        start.countDown();

        assertThat(done.await(30, TimeUnit.SECONDS))
                .as("所有并发请求应在超时前完成")
                .isTrue();
        assertThat(failure.get()).as("并发过程中不得抛出异常").isNull();
        assertThat(concurrentPeak.get())
                .as("同一会话的请求不得并发修改状态")
                .isEqualTo(1);
    }

    @Test
    @DisplayName("9.7 拿不到轮次时按配置拒绝，错误可区分")
    void aBusySessionRejectsConcurrentRequestsWithADistinguishableError() throws Exception {
        TenantResolver resolver = new TenantResolver() {
            @Override
            public String currentTenant() {
                return "tenant-a";
            }
        };
        TenantFilter tenantFilter = new TenantFilter(resolver);
        // 等待时间为零 —— 立即拒绝。
        SessionManager immediate = new SessionManager(
                new InMemoryAgentSessionStore(tenantFilter),
                new InMemorySessionEventStore(tenantFilter),
                eventStream,
                () -> "busy-session",
                resolver, Clock.systemUTC(), 0L);
        AgentSession session = immediate.create("customer-service", "1.0.0", "user-1");

        CountDownLatch holderEntered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Thread holder = new Thread(() -> immediate.withTurn(session.sessionId(), () -> {
            holderEntered.countDown();
            try {
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }
            return null;
        }));
        holder.start();
        assertThat(holderEntered.await(10, TimeUnit.SECONDS)).isTrue();

        assertThatThrownBy(() -> immediate.withTurn(session.sessionId(), () -> "second"))
                .as("并发请求被拒绝，错误可区分")
                .isInstanceOf(SessionBusyException.class)
                .hasMessageContaining("占用");

        release.countDown();
        holder.join(10_000);
    }

    @Test
    @DisplayName("9.6 会话事件流实时投递订阅者")
    void sessionEventsAreDeliveredToSubscribers() {
        AgentSession session = sessionManager.create("customer-service", "1.0.0", "user-1");

        // replay 通道不会自行完成，因此只取第一条事件（创建事件已发生）。
        java.util.List<SessionEvent> received = eventStream
                .stream(session.sessionId())
                .take(1)
                .collectList()
                .block(java.time.Duration.ofSeconds(2));

        assertThat(received)
                .as("订阅者能收到该会话的事件")
                .extracting(SessionEvent::type)
                .containsExactly(SessionEventType.SESSION_CREATED);
    }
}
