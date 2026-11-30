package io.github.itaudio.agentplatform.starter.loop;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.core.capability.loop.LoopGitPlatformRegistry;
import io.github.itaudio.agentplatform.core.capability.loop.LoopTaskTableRegistry;
import io.github.itaudio.agentplatform.loop.LoopClosureAutoConfiguration;
import io.github.itaudio.agentplatform.loop.LoopClosureFacade;
import io.github.itaudio.agentplatform.spi.loop.EvidenceBundle;
import io.github.itaudio.agentplatform.spi.loop.LoopRole;
import io.github.itaudio.agentplatform.spi.loop.LoopState;
import io.github.itaudio.agentplatform.spi.loop.VersionBinding;
import io.github.itaudio.agentplatform.starter.AgentPlatformAutoConfiguration;
import io.github.itaudio.agentplatform.starter.port.PortAssemblyAutoConfiguration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/**
 * 闭环接线的<b>容器级</b>守护 —— 验证「绑定写入的对象」与「门面读取的对象」是同一个。
 *
 * <p><b>为什么这条守护必须存在</b>：
 * 本平台出现过一个真实缺陷：闭环的两条端口明明配置了生产实现，
 * 装配后却一直报告「降级」。
 * 病因不是解析逻辑，而是<b>两个注册表实例</b> ——
 * 部署级绑定写进实例 A，闭环门面从实例 B 读，
 * 而 A 与 B 分别来自两个不同的自动配置，
 * 容器保证「A 就是 B」的唯一凭据是<b>装配顺序</b>，那不是保证。
 *
 * <p><b>为什么逐类单测发现不了</b>：
 * 校验器、门面、绑定器各自的行为都是对的，
 * 错的是「它们之间拿到的是不是同一个对象」。
 * 只有<b>真起容器</b>才能暴露这一点。
 *
 * <p><b>为什么断言走门面而不是查注册表</b>：
 * 「注册表里有值」在实例错配时<b>也成立</b> ——
 * 绑定确实写进了 A，A 里确实有值。
 * 真正会失败的是<b>门面那条路径</b>：门面读 B，B 是空的。
 * 因此断言必须走门面。
 */
class LoopClosureWiringTest {

    /**
     * 上下文运行器 —— 加载 Starter 与闭环层的自动配置。
     *
     * <p><b>为什么两个自动配置都要加载</b>：
     * 缺陷的本质就是「两个自动配置之间的协作」，
     * 只加载其中一个就复现不出来。
     */
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    PortAssemblyAutoConfiguration.class,
                    AgentPlatformAutoConfiguration.class,
                    LoopClosureAutoConfiguration.class))
            .withPropertyValues("agent-platform.loop.enabled=true");

    @Test
    @DisplayName("闭环接线 容器里闭环的两个落点注册表各自唯一")
    void loopRegistriesAreSingletonsInTheContainer() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();

            assertThat(context.getBeansOfType(LoopTaskTableRegistry.class))
                    .as("闭环任务表注册表在容器里必须只有一个 —— 两个实例就意味着绑定与读取会错配")
                    .hasSize(1);
            assertThat(context.getBeansOfType(LoopGitPlatformRegistry.class))
                    .as("Git 平台注册表在容器里必须只有一个")
                    .hasSize(1);
        });
    }

    @Test
    @DisplayName("闭环接线 端口绑定后门面能真正推进状态 —— 绑定不是空转")
    void facadeCanAdvanceAfterDeploymentBinding() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            LoopClosureFacade facade = context.getBean(LoopClosureFacade.class);

            // 部署级绑定已把实现接进注册表，门面因此能推进状态。
            // 若绑定写进了另一个实例，本断言会因「任务表端口未接入」而失败。
            facade.advance(
                    "task-wiring-1",
                    LoopRole.FIND,
                    LoopState.TODO,
                    EvidenceBundle.of("find", Instant.now()).withAll(Map.of(
                            "failureStep", "checkout",
                            "expectedResult", "200",
                            "actualResult", "500",
                            "environment", "local",
                            "buildVersion", "demo-0.1.0",
                            "artifactRef", "log-wiring-1",
                            "failureCategory", "CODE_DEFECT")),
                    new VersionBinding(null, null, null, null));

            assertThat(facade.trajectory("task-wiring-1"))
                    .as("推进应产生一条状态记录")
                    .hasSize(1);
            assertThat(facade.currentState("task-wiring-1").state())
                    .as("当前状态应为 todo")
                    .isEqualTo(LoopState.TODO);
        });
    }

    @Test
    @DisplayName("闭环接线 部署绑定结果覆盖两条闭环端口")
    void deploymentBindingCoversBothLoopPorts() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            @SuppressWarnings("unchecked")
            List<Object> bindings = context.getBean("loopDeploymentPortBindings", List.class);
            assertThat(bindings)
                    .as("部署级绑定应覆盖任务表与 Git 平台两条端口")
                    .hasSize(2);
        });
    }
}
