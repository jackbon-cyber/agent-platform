package io.github.itaudio.agentplatform.spi.governance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * 会话聚合根的规则守卫：终态判定、版本语义与不可逆性。
 */
class AgentSessionTest {

    private static final Instant NOW = Instant.parse("2026-12-14T00:00:00Z");

    @Test
    @DisplayName("活跃是唯一非终态")
    void activeIsTheOnlyNonTerminalState() {
        assertThat(SessionState.ACTIVE.isTerminal()).isFalse();
        assertThat(SessionState.TERMINATED.isTerminal()).isTrue();
        assertThat(SessionState.COMPLETED.isTerminal()).isTrue();
        assertThat(SessionState.FAILED.isTerminal()).isTrue();
        assertThat(SessionState.CANCELLED.isTerminal()).isTrue();
    }

    @Test
    @DisplayName("两个「版本」不混淆：智能体版本是字符串，乐观锁版本是长整型")
    void agentVersionAndRevisionAreDistinct() {
        AgentSession session = session(SessionState.ACTIVE, 3L);

        assertThat(session.version()).as("智能体版本").isEqualTo("1.0.0");
        assertThat(session.revision()).as("乐观锁版本").isEqualTo(3L);
    }

    @Test
    @DisplayName("乐观锁版本不能为负")
    void revisionCannotBeNegative() {
        assertThatThrownBy(() -> session(SessionState.ACTIVE, -1L))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("乐观锁版本");
    }

    @Test
    @DisplayName("状态迁移递增版本并写入终止时刻")
    void stateTransitionBumpsRevisionAndSetsTerminatedAt() {
        AgentSession active = session(SessionState.ACTIVE, 0L);

        AgentSession completed = active.withState(SessionState.COMPLETED, NOW);

        assertThat(completed.state()).isEqualTo(SessionState.COMPLETED);
        assertThat(completed.revision()).isEqualTo(1L);
        assertThat(completed.terminatedAt()).isEqualTo(NOW);
        assertThat(completed.isTerminal()).isTrue();
    }

    @ParameterizedTest
    @EnumSource(value = SessionState.class, names = {"TERMINATED", "COMPLETED", "FAILED", "CANCELLED"})
    @DisplayName("终态不可再迁移")
    void terminalStateCannotTransitionAgain(SessionState terminal) {
        AgentSession session = session(terminal, 1L);

        assertThatThrownBy(() -> session.withState(SessionState.ACTIVE, null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("终态");
    }

    @Test
    @DisplayName("非终态迁移不写终止时刻")
    void nonTerminalTransitionClearsTerminatedAt() {
        AgentSession session = session(SessionState.ACTIVE, 0L);
        assertThat(session.withState(SessionState.ACTIVE, NOW).terminatedAt()).isNull();
    }

    /**
     * 构造一个会话。
     *
     * @param state    状态
     * @param revision 乐观锁版本
     * @return 会话
     */
    private static AgentSession session(SessionState state, long revision) {
        return new AgentSession(
                "tenant-1", "session-1", "customer-service", "1.0.0", "user-1",
                state, NOW, state.isTerminal() ? NOW : null, revision);
    }
}
