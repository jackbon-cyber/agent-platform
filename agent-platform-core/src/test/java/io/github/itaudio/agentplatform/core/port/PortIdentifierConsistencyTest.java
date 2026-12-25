package io.github.itaudio.agentplatform.core.port;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.spi.audit.AuditSinkPort;
import io.github.itaudio.agentplatform.spi.audit.MetricsSourcePort;
import io.github.itaudio.agentplatform.spi.config.AiConfigSourcePort;
import io.github.itaudio.agentplatform.spi.config.AiRegistryPort;
import io.github.itaudio.agentplatform.spi.config.McpRegistryPort;
import io.github.itaudio.agentplatform.spi.eval.EvalDatasetPort;
import io.github.itaudio.agentplatform.spi.eval.EvalJudgePort;
import io.github.itaudio.agentplatform.spi.intent.IntentResolverPort;
import io.github.itaudio.agentplatform.spi.execution.ExecutionUnitPort;
import io.github.itaudio.agentplatform.spi.knowledge.KnowledgeIndexerPort;
import io.github.itaudio.agentplatform.spi.knowledge.KnowledgeRetrieverPort;
import io.github.itaudio.agentplatform.spi.memory.SemanticMemoryStorePort;
import io.github.itaudio.agentplatform.spi.message.MessageBusPort;
import io.github.itaudio.agentplatform.spi.mindstate.IntentReasoningPort;
import io.github.itaudio.agentplatform.spi.mindstate.MindStatePort;
import io.github.itaudio.agentplatform.spi.mindstate.ProvenancePort;
import io.github.itaudio.agentplatform.spi.model.ModelProviderPort;
import io.github.itaudio.agentplatform.spi.orchestration.McpToolInvokerPort;
import io.github.itaudio.agentplatform.spi.orchestration.SkillExecutionPort;
import io.github.itaudio.agentplatform.spi.orchestration.SubAgentExecutorPort;
import io.github.itaudio.agentplatform.spi.port.PortImplementationDescriptor;
import io.github.itaudio.agentplatform.spi.security.ThreatScannerPort;
import io.github.itaudio.agentplatform.spec.PortImplementationIds;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 端口标识的三处登记一致性守护 —— SPI 契约、spec 标识表、契约验证清单。
 *
 * <p><b>它防的是什么缺陷</b>：
 * 端口体系有三张必须彼此一致的表：
 * <ol>
 *   <li><b>SPI 契约表</b>：每个端口接口的 {@code PORT_ID} 常量；</li>
 *   <li><b>spec 标识表</b>（{@link PortImplementationIds}）：
 *       「哪些端口有哪些实现」的权威表；</li>
 *   <li><b>契约验证清单</b>（{@link ContractVerificationCatalog}）：
 *       「哪些实现跑过契约测试」的权威表。</li>
 * </ol>
 * 三张表任一漂移，后果都是<b>静默</b>的：
 * <ul>
 *   <li>SPI 有端口但 spec 表里没有 → 该端口的实现在装配期<b>选不出来</b>，
 *       而用户看到的只是「端口不可用」；</li>
 *   <li>spec 表有端口但契约清单里没有 → 该端口的实现<b>过不了装配期门禁</b>，
 *       而用户看到的只是「实现未通过契约测试」—— 真实原因是「清单没登记」。</li>
 * </ol>
 * 这类缺陷没有任何单测会失败，只能靠这道<b>双向</b>比对守护。
 *
 * <p><b>为什么用显式枚举而不是反射扫描 SPI 包</b>：
 * 反射扫描依赖类路径布局与加载顺序，
 * 在 SPI 有 15 个端口、core 是它的下游这样的规模下，
 * 显式枚举<b>更难漏</b> ——
 * 新增端口时编译器会因「枚举里没有它」而提示，
 * 而反射扫描需要运行时才发现「少了一个」。
 * 显式枚举的代价是「新增端口要改这里」，
 * 那是<b>刻意</b>的成本 —— 它让「新增端口时忘了登记」变成编译期可见的事。
 */
class PortIdentifierConsistencyTest {

    /**
     * 全部端口标识 —— 与 SPI 契约逐项对应。
     *
     * <p><b>新增端口时必须同步改这里</b>：
     * 漏改的后果是这道守护失去对新增端口的覆盖，
     * 而漏改本身不会让任何别的测试失败。
     */
    private static final List<String> SPI_PORT_IDS = List.of(
            AuditSinkPort.PORT_ID,
            MetricsSourcePort.PORT_ID,
            AiConfigSourcePort.PORT_ID,
            AiRegistryPort.PORT_ID,
            McpRegistryPort.PORT_ID,
            EvalDatasetPort.PORT_ID,
            EvalJudgePort.PORT_ID,
            IntentResolverPort.PORT_ID,
            KnowledgeIndexerPort.PORT_ID,
            KnowledgeRetrieverPort.PORT_ID,
            SemanticMemoryStorePort.PORT_ID,
            MessageBusPort.PORT_ID,
            ModelProviderPort.PORT_ID,
            McpToolInvokerPort.PORT_ID,
            SkillExecutionPort.PORT_ID,
            SubAgentExecutorPort.PORT_ID,
            ThreatScannerPort.PORT_ID,
            MindStatePort.PORT_ID,
            ProvenancePort.PORT_ID,
            IntentReasoningPort.PORT_ID,
            ExecutionUnitPort.PORT_ID);

    @Test
    @DisplayName("端口清单 SPI 契约的每个端口都必须登记在 spec 标识表里")
    void everySpiPortIsRegisteredInTheImplementationIdsTable() {
        Set<String> registered = new LinkedHashSet<>(PortImplementationIds.byPort().keySet());

        List<String> missing = new ArrayList<>();
        for (String portId : SPI_PORT_IDS) {
            if (!registered.contains(portId)) {
                missing.add(portId);
            }
        }

        assertThat(missing)
                .as("SPI 里定义了的端口必须在 spec 标识表里登记 —— "
                        + "漏登记会让该端口的实现永远选不出来，而症状只显示「端口不可用」：%s", missing)
                .isEmpty();
    }

    @Test
    @DisplayName("端口清单 spec 标识表不得登记 SPI 里不存在的端口")
    void theImplementationIdsTableMustNotRegisterPhantomPorts() {
        Set<String> spiPorts = new LinkedHashSet<>(SPI_PORT_IDS);

        List<String> phantom = new ArrayList<>();
        for (String portId : PortImplementationIds.byPort().keySet()) {
            if (!spiPorts.contains(portId)) {
                phantom.add(portId);
            }
        }

        assertThat(phantom)
                .as("spec 标识表登记了 SPI 里不存在的端口 —— 该端口无法被任何契约实现：%s", phantom)
                .isEmpty();
    }

    @Test
    @DisplayName("端口清单 SPI 契约的每个端口都必须登记在契约验证清单里")
    void everySpiPortIsRegisteredInTheContractVerificationCatalog() {
        Set<String> catalogPorts = ContractVerificationCatalog.verified().keySet();

        List<String> missing = new ArrayList<>();
        for (String portId : SPI_PORT_IDS) {
            if (!catalogPorts.contains(portId)) {
                missing.add(portId);
            }
        }

        assertThat(missing)
                .as("SPI 里定义了的端口必须在契约验证清单里登记 —— "
                        + "漏登记会让该端口的实现过不了装配期门禁，"
                        + "而症状只显示「实现未通过契约测试」：%s", missing)
                .isEmpty();
    }

    @Test
    @DisplayName("端口清单 契约验证清单不得登记 SPI 里不存在的端口")
    void theContractVerificationCatalogMustNotRegisterPhantomPorts() {
        Set<String> spiPorts = new LinkedHashSet<>(SPI_PORT_IDS);

        List<String> phantom = new ArrayList<>();
        for (String portId : ContractVerificationCatalog.verified().keySet()) {
            if (!spiPorts.contains(portId)) {
                phantom.add(portId);
            }
        }

        assertThat(phantom)
                .as("契约验证清单登记了 SPI 里不存在的端口 —— 该端口没有任何契约可验：%s", phantom)
                .isEmpty();
    }

    @Test
    @DisplayName("端口清单 每个端口都必须至少有一个实现 —— 空端口是设计漏洞")
    void everyPortHasAtLeastOneImplementation() {
        List<String> empty = new ArrayList<>();
        for (String portId : SPI_PORT_IDS) {
            if (PortImplementationIds.ofPort(portId).isEmpty()) {
                empty.add(portId);
            }
        }

        assertThat(empty)
                .as("每个端口都必须至少登记一个实现 —— 空端口意味着「这个端口永远不可用」：%s", empty)
                .isEmpty();
    }

    @Test
    @DisplayName("端口清单 每个端口都必须至少有一个降级实现 —— 依赖不可用时要有退路")
    void everyPortHasAtLeastOneDegradedImplementation() {
        List<String> withoutDegraded = new ArrayList<>();
        for (PortImplementationDescriptor descriptor : PortImplementationCatalog.descriptors()) {
            if (descriptor.degradation()) {
                continue;
            }
            boolean hasDegraded = false;
            for (PortImplementationDescriptor other : PortImplementationCatalog.descriptors()) {
                if (other.portId().equals(descriptor.portId()) && other.degradation()) {
                    hasDegraded = true;
                    break;
                }
            }
            if (!hasDegraded && !withoutDegraded.contains(descriptor.portId())) {
                withoutDegraded.add(descriptor.portId());
            }
        }

        assertThat(withoutDegraded)
                .as("每个端口都必须至少有一个降级实现 —— 依赖不可用时平台应当降级而不是直接失败：%s",
                        withoutDegraded)
                .isEmpty();
    }

    @Test
    @DisplayName("端口清单 实现标识必须以端口标识为前缀 —— 避免张冠李戴")
    void implementationIdsMustBePrefixedByTheirPortId() {
        List<String> violations = new ArrayList<>();
        for (PortImplementationDescriptor descriptor : PortImplementationCatalog.descriptors()) {
            if (!descriptor.id().startsWith(descriptor.portId() + ".")) {
                violations.add(descriptor.id() + " → " + descriptor.portId());
            }
        }

        assertThat(violations)
                .as("实现标识必须以端口标识为前缀 —— 否则「端口与实现的对应关系」"
                        + "只能靠人工记忆，出错时无从察觉：%s", violations)
                .isEmpty();
    }
}
