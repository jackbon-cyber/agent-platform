package io.github.itaudio.agentplatform.starter.example;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.core.AgentAssembler;
import io.github.itaudio.agentplatform.runtime.AgentRuntime;
import io.github.itaudio.agentplatform.runtime.session.SessionManager;
import io.github.itaudio.agentplatform.spi.governance.AgentSession;
import io.github.itaudio.agentplatform.spi.governance.CurrentVersionPointer;
import io.github.itaudio.agentplatform.spi.governance.GovernanceAuditRecorder;
import io.github.itaudio.agentplatform.spi.governance.SessionState;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;

/**
 * 最小示例工程的<b>真实启动验证</b> —— 9.11。
 *
 * <p><b>为什么这条测试不可省略</b>：
 * 「引入 Starter 即获得装配入口与配置约定」若只在
 * {@code ApplicationContextRunner} 里验证，仍可能漏掉
 * 「Spring Boot 应用真正启动时自动配置被加载」这一环 ——
 * {@code AutoConfiguration.imports} 没登记、或类路径不对，
 * 应用能起来但平台 Bean 一个都没有。
 *
 * <p>本测试用 {@link SpringBootTest} <b>真起一个 Spring Boot 应用</b>
 * （走完整的自动配置装配链路），并断言平台装配入口与会话管理器都已就绪。
 */
@SpringBootTest(classes = MinimalExampleApplication.class)
class MinimalExampleApplicationTest {

    /** 应用上下文。 */
    @Autowired
    private ApplicationContext context;

    @Test
    @DisplayName("9.11 最小示例工程引入 Starter 后可直接启动，且装配完成")
    void theMinimalExampleStartsWithTheAssemblyEntryPointReady() {
        assertThat(context.getBean(AgentRuntime.class))
                .as("业务工程引入 Starter 即获得装配入口")
                .isNotNull();
        assertThat(context.getBean(AgentAssembler.class))
                .as("装配门面就绪")
                .isNotNull();
        assertThat(context.getBean(SessionManager.class))
                .as("会话管理器就绪")
                .isNotNull();
    }

    @Test
    @DisplayName("9.11 最小示例工程里会话能力可直接使用")
    void theMinimalExampleCanUseTheSessionCapability() {
        SessionManager sessionManager = context.getBean(SessionManager.class);

        AgentSession session = sessionManager.create("demo-agent", "1.0.0", "demo-user");

        assertThat(session.sessionId()).isNotBlank();
        assertThat(session.state()).isEqualTo(SessionState.ACTIVE);
        assertThat(sessionManager.events(session.sessionId()))
                .as("会话事件被记录")
                .isNotEmpty();
    }

    @Test
    @DisplayName("9.11 最小示例工程真实起应用时，治理面审计出口已就绪")
    void theMinimalExampleHasTheGovernanceAuditRecorderReady() {
        assertThat(context.getBean(GovernanceAuditRecorder.class))
                .as("运行期动作要有地方可查 —— 审计出口必须随 Starter 一起就绪")
                .isNotNull();
        assertThat(context.getBean(CurrentVersionPointer.class))
                .as("「当前生效版本」指针必须随 Starter 一起就绪")
                .isNotNull();
    }
}
