package io.github.itaudio.agentplatform.core.capability.multiagent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.core.capability.tracing.SessionEvent;
import io.github.itaudio.agentplatform.core.capability.tracing.SessionEventStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 子智能体留痕出口的行为守护 —— 落点在平台既有的会话事件流。
 *
 * <p><b>守护的核心命题</b>：留痕必须落到<b>既有的</b>会话事件流上，
 * 且事件类型为「子智能体事件」、携带运行标识与子智能体标识 ——
 * 这样前端与审计读的是同一条通道，不需要猜「哪条通道里有这次派发」。
 */
class SessionEventSubAgentTraceSinkTest {

    @Test
    @DisplayName("留痕必须落到会话事件流，且事件为子智能体事件")
    void traceIsPublishedToTheSessionEventStream() {
        SessionEventStream eventStream = new SessionEventStream();
        SessionEventSubAgentTraceSink sink = new SessionEventSubAgentTraceSink(eventStream);

        sink.record("run-1", "researcher");

        assertThat(eventStream.history("run-1"))
                .hasSize(1)
                .first()
                .satisfies(event -> {
                    assertThat(event.kind()).isEqualTo(SessionEvent.Kind.SUBAGENT_EVENT);
                    assertThat(event.runId()).isEqualTo("run-1");
                    assertThat(event.payload()).isEqualTo("researcher");
                });
    }

    @Test
    @DisplayName("多次派发必须按派发顺序留痕")
    void multipleTracesKeepDispatchOrder() {
        SessionEventStream eventStream = new SessionEventStream();
        SessionEventSubAgentTraceSink sink = new SessionEventSubAgentTraceSink(eventStream);

        sink.record("run-1", "first");
        sink.record("run-1", "second");

        assertThat(eventStream.history("run-1"))
                .extracting(SessionEvent::payload)
                .containsExactly("first", "second");
    }

    @Test
    @DisplayName("运行标识或子智能体标识缺失时必须拒绝 —— 指向不明的留痕不可用")
    void blankIdentifiersAreRejected() {
        SessionEventSubAgentTraceSink sink =
                new SessionEventSubAgentTraceSink(new SessionEventStream());

        assertThatThrownBy(() -> sink.record(null, "researcher"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("运行标识");
        assertThatThrownBy(() -> sink.record("run-1", "  "))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("子智能体标识");
    }

    @Test
    @DisplayName("事件流不能为空")
    void nullEventStreamIsRejected() {
        assertThatThrownBy(() -> new SessionEventSubAgentTraceSink(null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("会话事件流");
    }
}
