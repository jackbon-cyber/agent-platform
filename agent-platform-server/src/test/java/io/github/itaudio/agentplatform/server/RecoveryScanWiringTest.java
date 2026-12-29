package io.github.itaudio.agentplatform.server;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.runtime.recovery.RecoveryScanScheduler;
import io.github.itaudio.agentplatform.server.config.PlatformServerProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.ActiveProfiles;

/**
 * 恢复扫描接线的守卫。
 *
 * <p><b>它防的是哪类缺陷</b>：「恢复代码存在，但生产装配没接上」。
 * 单元测试自己 {@code new} 出组件，永远全绿；
 * 只有从真实容器里取，才能证明部署形态下它真的在那儿。
 *
 * <p><b>默认开启</b>：由 {@link #disabledByDefault} 在属性层守住
 * 「未配置即开启，显式 false 才关闭」这一部署默认。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "agent-platform.recovery-scan.enabled=true",
            "agent-platform.recovery-scan.interval-seconds=3600",
            "agent-platform.recovery-scan.limit=5"
        })
@ActiveProfiles("test")
class RecoveryScanWiringTest {

    /** 容器。 */
    @Autowired
    private ApplicationContext context;

    @Test
    @DisplayName("显式开启后容器里真的存在扫描调度器，且首轮已执行")
    void enabledWiresScheduler() {
        assertThat(context.getBeanNamesForType(RecoveryScanScheduler.class))
                .as("开启了就必须真的装配上，否则「恢复」只是文档里的说法")
                .isNotEmpty();
        RecoveryScanScheduler scheduler = context.getBean(RecoveryScanScheduler.class);
        assertThat(scheduler.completedRounds())
                .as("首轮立即执行：等一个完整间隔才第一次扫描，重启后的第一分钟就是盲区")
                .isGreaterThanOrEqualTo(1);
        assertThat(scheduler.lastFailure()).isEmpty();
    }

    @Test
    @DisplayName("未配置时扫描默认开启，显式 false 才关闭")
    void disabledByDefault() {
        PlatformServerProperties.RecoveryScan unset =
                new PlatformServerProperties.RecoveryScan(null, null, null);
        assertThat(unset.enabledOrDefault())
                .as("卡住的调用若无人扫描就永远没人发现，默认必须开启")
                .isTrue();
        assertThat(new PlatformServerProperties.RecoveryScan(false, null, null).enabledOrDefault())
                .as("显式关闭是部署方的选择，必须仍然有效")
                .isFalse();
        assertThat(unset.intervalSecondsOrDefault()).isPositive();
        assertThat(unset.limitOrDefault()).isPositive();
    }
}
