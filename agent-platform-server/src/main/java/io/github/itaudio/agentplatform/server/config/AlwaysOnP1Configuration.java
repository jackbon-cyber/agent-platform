package io.github.itaudio.agentplatform.server.config;

import io.github.itaudio.agentplatform.adapter.orchestration.subagent.InProcessSubAgentExecutor;
import io.github.itaudio.agentplatform.core.capability.DefaultCapabilityWiring;
import io.github.itaudio.agentplatform.core.capability.sandbox.SandboxCapability;
import io.github.itaudio.agentplatform.server.service.AlwaysOnMainChainService;
import io.github.itaudio.agentplatform.server.service.ApprovalService;
import io.github.itaudio.agentplatform.server.service.HelperContextOffloader;
import io.github.itaudio.agentplatform.spi.eval.EvalDatasetPort;
import io.github.itaudio.agentplatform.spi.execution.ExecutionUnitPort;
import io.github.itaudio.agentplatform.spi.inbound.InboundEventStore;
import io.github.itaudio.agentplatform.spi.inbound.TurnLeaseStore;
import io.github.itaudio.agentplatform.spi.inbound.UserDeliveryStore;
import io.github.itaudio.agentplatform.spi.orchestration.SubAgentExecutorPort;
import java.time.Clock;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 常驻 Agent P1/P2 编排装配 —— 沙箱工具调用、Helper 上下文卸载与 Eval 飞轮。
 *
 * <p><b>为什么由本配置创建沙箱能力</b>：复用
 * {@link DefaultCapabilityWiring#selectSandboxBackend()} 的部署探针，
 * 按 microVM → 容器 → 集群的优先级选取后端；
 * 后端不可用时能力为 {@code null}，沙箱工具调用明确失败而不静默退化。
 * 业务方声明自己的 {@link SandboxCapability} Bean 即可覆盖。
 *
 * <p><b>为什么单独提供 Helper 执行器 Bean</b>：Helper 的执行形态
 * （同进程 / 远程委派）由部署侧替换 {@link SubAgentExecutorPort} 实现；
 * 这里给一个零外部依赖的默认实现，业务方声明自己的 Bean 即覆盖。
 *
 * <p><b>Eval 飞轮是可选装配</b>：仅当上下文存在 {@link EvalDatasetPort} 时
 * 失败案例才会沉淀为回归样本；缺少数据集端口时主链路照常运行，
 * 不因评估设施未部署而阻断业务。
 */
@Configuration(proxyBeanMethods = false)
public class AlwaysOnP1Configuration {

    /**
     * 常驻 Agent 主链路 —— 接入沙箱工具调用与 Eval 飞轮。
     *
     * @param inboundEventStore 事件去重存储
     * @param turnLeaseStore    Turn 租约存储
     * @param userDeliveryStore 对外投递存储
     * @param executionUnit     执行单元
     * @param approvalService   审批服务
     * @param clock             时钟
     * @param sandboxProvider   沙箱能力；未提供时沙箱工具明确不可用
     * @param evalProvider      评估数据集端口；未提供时不沉淀失败样本
     * @return 主链路编排服务
     */
    @Bean
    @ConditionalOnMissingBean(AlwaysOnMainChainService.class)
    public AlwaysOnMainChainService alwaysOnMainChainService(
            InboundEventStore inboundEventStore,
            TurnLeaseStore turnLeaseStore,
            UserDeliveryStore userDeliveryStore,
            ExecutionUnitPort executionUnit,
            ApprovalService approvalService,
            Clock clock,
            ObjectProvider<SandboxCapability> sandboxProvider,
            ObjectProvider<EvalDatasetPort> evalProvider) {
        return new AlwaysOnMainChainService(
                inboundEventStore, turnLeaseStore, userDeliveryStore,
                executionUnit, approvalService, clock,
                sandboxProvider.getIfAvailable(), evalProvider.getIfAvailable());
    }

    /**
     * 沙箱能力 —— 使用与能力注册表同一套部署探针。
     *
     * @return 沙箱能力；无可用后端时返回 {@code null}
     */
    @Bean("alwaysOnSandboxCapability")
    @ConditionalOnMissingBean(SandboxCapability.class)
    public SandboxCapability alwaysOnSandboxCapability() {
        DefaultCapabilityWiring.SandboxBackendSelection selection =
                DefaultCapabilityWiring.selectSandboxBackend();
        if (selection == null || !selection.backend().available()) {
            return null;
        }
        return new SandboxCapability(selection.backend());
    }

    /**
     * Helper 上下文卸载器。
     *
     * @param executorProvider 子智能体执行端口；未提供时退回同进程执行
     * @return 卸载器
     */
    @Bean
    @ConditionalOnMissingBean(HelperContextOffloader.class)
    public HelperContextOffloader helperContextOffloader(
            ObjectProvider<SubAgentExecutorPort> executorProvider) {
        SubAgentExecutorPort executor = executorProvider.getIfAvailable();
        if (executor == null) {
            // 默认同进程执行：无外部子智能体框架时仍可派发并回收 Helper。
            executor = new InProcessSubAgentExecutor(
                    request -> "Helper " + request.subAgentName() + " 已接收任务: "
                            + request.instruction());
        }
        return new HelperContextOffloader(executor);
    }
}
