package io.github.itaudio.agentplatform.adapter;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.spi.capability.AgentHandle;
import io.github.itaudio.agentplatform.spi.capability.AgentInvoker.InvocationResult;
import io.agentscope.harness.agent.HarnessAgent;
import java.time.Duration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 框架调用实现的单测 —— 钉住「调用必须真正执行」这条底线。
 *
 * <p><b>为什么要用真框架跑</b>：本测试装配真实的框架智能体并真正驱动它执行，
 * 而不是用替身假装调用发生过 —— 否则「调用被真正执行」这条断言就是空转的。
 * 模型侧用替身（无 API Key、无网络），框架侧是真的。
 */
class FrameworkAgentInvokerTest {

    /** 测试用的模型替身。 */
    private InvocationTestModel model;

    /** 装配出的框架智能体。 */
    private HarnessAgent frameworkAgent;

    /** 平台侧句柄。 */
    private AgentHandle handle;

    /** 被测实现。 */
    private FrameworkAgentInvoker invoker;

    @BeforeEach
    void setUp() {
        model = InvocationTestModel.register();
        frameworkAgent = HarnessAgent.builder()
                .name("invocation-test-agent")
                .model(InvocationTestModel.MODEL_NAME)
                .build();
        handle = new FrameworkAgentHandle(frameworkAgent);
        invoker = new FrameworkAgentInvoker(Duration.ofSeconds(30));
    }

    @Test
    @DisplayName("2.5 正常调用真正驱动智能体执行并返回文本响应")
    void invokingReallyDrivesTheAgentAndReturnsText() {
        InvocationResult result = invoker.invoke(handle, "session-1", "你好");

        assertThat(result.success())
                .as("调用必须真正成功 —— 占位实现返回的失败不算")
                .isTrue();
        assertThat(result.output()).isEqualTo(InvocationTestModel.RESPONSE_TEXT);
        assertThat(model.callCount())
                .as("模型必须被真正调用过 —— 否则「成功」只是空转")
                .isPositive();
        assertThat(model.received("你好"))
                .as("用户输入必须确实送达模型")
                .isTrue();
    }

    @Test
    @DisplayName("2.7 未指定智能体时失败，且不触发框架调用")
    void invokingWithoutAnAgentFailsWithoutTouchingTheFramework() {
        InvocationResult result = invoker.invoke(null, "session-1", "你好");

        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("未指定");
        assertThat(model.callCount())
                .as("参数校验失败时不应触发框架调用")
                .isZero();
    }

    @Test
    @DisplayName("2.7 空输入时失败，且不触发框架调用")
    void invokingWithBlankInputFailsWithoutTouchingTheFramework() {
        InvocationResult result = invoker.invoke(handle, "session-1", "   ");

        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("输入不能为空");
        assertThat(model.callCount())
                .as("参数校验失败时不应触发框架调用")
                .isZero();
    }

    @Test
    @DisplayName("2.5 未装配的句柄失败并指明装配阶段")
    void invokingWithAnUnboundHandleFailsWithAssemblyReason() {
        InvocationResult result = invoker.invoke(new FrameworkAgentHandle(null), "session-1", "你好");

        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("装配");
        assertThat(model.callCount()).isZero();
    }

    @Test
    @DisplayName("2.5 非框架实现的句柄失败而不是静默成功")
    void invokingWithAForeignHandleFails() {
        AgentHandle foreignHandle = new AgentHandle() {
            @Override
            public boolean available() {
                return true;
            }

            @Override
            public String name() {
                return "foreign";
            }

            @Override
            public String description() {
                return "";
            }
        };

        InvocationResult result = invoker.invoke(foreignHandle, "session-1", "你好");

        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("装配");
    }

    @Test
    @DisplayName("2.6 调用过程中抛出异常时归因到执行阶段，且原因含类型但不含堆栈")
    void anExceptionDuringInvocationIsAttributedToTheExecutionStage() {
        model.failWith(new IllegalStateException("模型服务端不可达"));

        InvocationResult result = invoker.invoke(handle, "session-1", "你好");

        assertThat(result.success()).isFalse();
        assertThat(result.error())
                .as("失败原因须指明发生在执行阶段")
                .contains("执行阶段");
        assertThat(result.error())
                .as("失败原因须含可定位的异常类型或消息")
                .contains("模型服务端不可达");
        assertThat(result.error())
                .as("异常堆栈不得暴露给调用方")
                .doesNotContain("\tat ");
    }

    @Test
    @DisplayName("2.6 失败原因不含堆栈")
    void failureReasonCarriesNoStackTrace() {
        InvocationResult result = invoker.invoke(null, "session-1", "你好");

        assertThat(result.error())
                .as("异常堆栈不得暴露给调用方")
                .doesNotContain("\tat ")
                .doesNotContain("Exception in thread");
    }

    @Test
    @DisplayName("2.3 不同会话的状态互不可见")
    void differentSessionsDoNotSeeEachOthersShortTermMemory() {
        invoker.invoke(handle, "session-a", "第一个会话的专属内容");

        assertThat(contextOf("session-a"))
                .as("本会话的短时记忆应含本次输入")
                .contains("第一个会话的专属内容");
        assertThat(contextOf("session-b"))
                .as("另一会话不得看见本会话的短时记忆 —— 会话隔离的落点")
                .doesNotContain("第一个会话的专属内容");
    }

    @Test
    @DisplayName("2.3 同一会话内状态延续")
    void theSameSessionSeesItsOwnEarlierTurns() {
        invoker.invoke(handle, "session-a", "第一轮要说的话");

        invoker.invoke(handle, "session-a", "第二轮要说的话");

        assertThat(contextOf("session-a"))
                .as("同一会话的后一次调用应看得到该会话前一次留下的短时记忆")
                .contains("第一轮要说的话")
                .contains("第二轮要说的话");
    }

    @Test
    @DisplayName("2.3 同一智能体在不同会话下各自独立")
    void differentSessionsAreIsolated() {
        invoker.invoke(handle, "session-a", "第一个会话");
        invoker.invoke(handle, "session-b", "第二个会话");

        assertThat(model.callCount())
                .as("两次调用都应真正驱动模型")
                .isGreaterThanOrEqualTo(2);
        assertThat(resultOf(invoker.invoke(handle, "session-a", "再问一次")).success())
                .as("会话内再次调用必须仍然成功")
                .isTrue();
    }

    @Test
    @DisplayName("2.1 公开签名不含框架类型")
    void publicSignatureCarriesNoFrameworkTypes() {
        for (java.lang.reflect.Method method : FrameworkAgentInvoker.class.getDeclaredMethods()) {
            if (!java.lang.reflect.Modifier.isPublic(method.getModifiers())) {
                continue;
            }
            assertThat(method.getReturnType().getName())
                    .as("公开方法的返回类型不得是框架类型: " + method.getName())
                    .doesNotStartWith("io.agentscope");
            for (Class<?> parameterType : method.getParameterTypes()) {
                assertThat(parameterType.getName())
                        .as("公开方法的参数类型不得是框架类型: " + method.getName())
                        .doesNotStartWith("io.agentscope");
            }
        }
    }

    /**
     * 取出某会话的短时记忆文本。
     *
     * @param sessionId 会话标识
     * @return 会话上下文文本
     */
    private String contextOf(String sessionId) {
        io.agentscope.core.state.AgentState state =
                frameworkAgent.getDelegate().getAgentState(null, sessionId);
        return String.join("\n", new AgentStateAccessor(state).conversationContext());
    }

    /**
     * 取出调用结果 —— 让断言读起来更紧凑。
     *
     * @param result 调用结果
     * @return 调用结果
     */
    private static InvocationResult resultOf(InvocationResult result) {
        return result;
    }
}
