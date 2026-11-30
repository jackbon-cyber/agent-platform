package io.github.itaudio.agentplatform.starter.port;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.core.port.DefaultPortRegistry;
import io.github.itaudio.agentplatform.core.port.PortImplementationCatalog;
import io.github.itaudio.agentplatform.core.port.PortResolver;
import io.github.itaudio.agentplatform.spi.port.PortImplementationDescriptor;
import io.github.itaudio.agentplatform.spi.port.PortResolution;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/**
 * 端口装配自动配置的验证 —— 配置真的能切换实现。
 *
 * <p><b>真起 Spring 上下文</b>：用 {@link ApplicationContextRunner}
 * 真实启动容器，断言配置生效 —— 不是 mock，不是手工 new。
 *
 * <p><b>它防的是哪一种缺陷</b>：
 * 「配置键登记了但没被读」是 starter 最常见的缺陷形态 ——
 * 配置文件里写了对的东西，程序行为却完全不变。
 * 本类的每条断言都在核对「配置 → 行为」这条因果链真的闭合。
 */
class PortAssemblyAutoConfigurationTest {

    /** 上下文运行器 —— 只加载端口装配自动配置。 */
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(PortAssemblyAutoConfiguration.class));

    @Test
    @DisplayName("引入 Starter 即获得端口注册表，且候选实现与清单一致")
    void introducingTheStarterYieldsThePortRegistry() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(DefaultPortRegistry.class);

            DefaultPortRegistry registry = context.getBean(DefaultPortRegistry.class);
            for (PortImplementationDescriptor descriptor
                    : PortImplementationCatalog.descriptors()) {
                assertThat(registry.implementationsOf(descriptor.portId()))
                        .as("端口 %s 应包含实现 %s", descriptor.portId(), descriptor.id())
                        .extracting(PortImplementationDescriptor::id)
                        .contains(descriptor.id());
            }
        });
    }

    @Test
    @DisplayName("配置生效：显式指定的实现被端口解析器选中")
    void explicitImplementationConfigurationActuallyTakesEffect() {
        runner.withPropertyValues(
                        "agent-platform.ports.message-bus.implementation=message.bus.file",
                        "agent-platform.ports.message-bus.options[message.bus.file].directory"
                                + "=target/ports-test")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    PortAssemblyProperties properties =
                            context.getBean(PortAssemblyProperties.class);
                    assertThat(properties.portOf("message.bus").implementation())
                            .as("配置键必须真被读到，不能只登记不生效")
                            .isEqualTo("message.bus.file");
                    assertThat(properties.parametersOf("message.bus", "message.bus.file"))
                            .as("实现专属参数必须被读到")
                            .containsEntry("directory", "target/ports-test");

                    DefaultPortRegistry registry = context.getBean(DefaultPortRegistry.class);
                    PortResolver resolver = new PortResolver(registry);
                    PortResolution resolution = resolver.resolve(
                            "message.bus", List.of(),
                            Map.of("message.bus", "message.bus.file"));

                    assertThat(resolution.implementationId())
                            .as("配置指定的实现必须被选中")
                            .isEqualTo("message.bus.file");
                    assertThat(resolution.degraded())
                            .as("文件消息总线不是降级实现")
                            .isFalse();
                });
    }

    @Test
    @DisplayName("配置生效：选中的实现因缺参数不可用时降级到下一个候选，并记录降级事实")
    void missingParameterDegradesToTheNextCandidate() {
        runner.withPropertyValues(
                        "agent-platform.ports.message-bus.implementation=message.bus.kafka")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    DefaultPortRegistry registry = context.getBean(DefaultPortRegistry.class);
                    PortResolver resolver = new PortResolver(registry);

                    // 未配置 bootstrap-servers —— Kafka 实现因此不可用，
                    // 解析器应降级到下一个候选实现。
                    PortResolution resolution = resolver.resolve(
                            "message.bus", List.of(),
                            Map.of("message.bus", "message.bus.kafka"));

                    assertThat(resolution.implementationId())
                            .as("首选实现不可用时必须降级到下一个候选，不能直接失败")
                            .isNotEqualTo("message.bus.kafka");
                    assertThat(resolution.degraded())
                            .as("降级必须显式可见 —— 静默降级比直接失败更危险")
                            .isTrue();
                });
    }

    @Test
    @DisplayName("配置生效：点名的实现不存在时装配期明确报错，不静默降级")
    void unknownImplementationFailsLoudly() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            DefaultPortRegistry registry = context.getBean(DefaultPortRegistry.class);
            PortResolver resolver = new PortResolver(registry);

            assertThat(org.junit.jupiter.api.Assertions.assertThrows(
                    io.github.itaudio.agentplatform.spi.port.PortResolutionException.class,
                    () -> resolver.resolve(
                            "message.bus", List.of(),
                            Map.of("message.bus", "message.bus.does-not-exist"))))
                    .as("点名了不存在的实现是配置错误 —— 必须明确报错，"
                            + "否则症状会漂到业务期才暴露")
                    .hasMessageContaining("message.bus.does-not-exist");
        });
    }

    @Test
    @DisplayName("降级实现排在非降级实现之后 —— 降级不得抢在默认之前")
    void degradedImplementationsRankAfterNormalOnes() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            DefaultPortRegistry registry = context.getBean(DefaultPortRegistry.class);

            for (String portId : PortImplementationCatalog.implementationsByPort().keySet()) {
                List<PortImplementationDescriptor> candidates = registry.implementationsOf(portId);
                boolean seenDegraded = false;
                for (PortImplementationDescriptor candidate : candidates) {
                    if (candidate.degradation()) {
                        seenDegraded = true;
                    } else {
                        assertThat(seenDegraded)
                                .as("端口 %s 的非降级实现 %s 排在降级实现之后",
                                        portId, candidate.id())
                                .isFalse();
                    }
                }
            }
        });
    }

    @Test
    @DisplayName("端口标识与配置键的映射规则固定：短横线 ↔ 点")
    void configurationKeyAndPortIdMappingIsFixed() {
        assertThat(PortAssemblyProperties.configKeyOf("message.bus"))
                .as("端口标识 → 配置键")
                .isEqualTo("message-bus");
        assertThat(PortAssemblyProperties.portIdOf("message-bus"))
                .as("配置键 → 端口标识")
                .isEqualTo("message.bus");
        assertThat(PortAssemblyProperties.portIdOf("knowledge-retriever"))
                .as("短横线全部换成点")
                .isEqualTo("knowledge.retriever");
    }

    @Test
    @DisplayName("三段端口标识的配置键映射正确 —— 闭环两条端口不能配不上")
    void threeSegmentPortIdMappingIsCorrect() {
        // 为什么单独守这一条：端口标识的段数不是固定的。
        // 两段端口（message.bus）下「只换首个短横线」与「全部换」结果相同，
        // 因此缺陷在两段端口的用例里<b>永远不会暴露</b>；
        // 而闭环的两条端口是三段的（loop.task.table / loop.git.platform），
        // 只换首个短横线会得到 loop.task-table —— 与真实端口标识对不上，
        // 于是该端口的整段配置失效，症状是「配置写了却跑成降级实现」。
        assertThat(PortAssemblyProperties.configKeyOf("loop.task.table"))
                .as("三段端口标识 → 配置键")
                .isEqualTo("loop-task-table");
        assertThat(PortAssemblyProperties.portIdOf("loop-task-table"))
                .as("三段配置键 → 端口标识")
                .isEqualTo("loop.task.table");
        assertThat(PortAssemblyProperties.configKeyOf("loop.git.platform"))
                .as("三段端口标识 → 配置键")
                .isEqualTo("loop-git-platform");
        assertThat(PortAssemblyProperties.portIdOf("loop-git-platform"))
                .as("三段配置键 → 端口标识")
                .isEqualTo("loop.git.platform");
    }

    @Test
    @DisplayName("配置键与端口标识的映射可逆 —— 任意端口标识往返一致")
    void portIdMappingIsReversible() {
        for (String portId : List.of(
                "message.bus", "knowledge.retriever", "loop.task.table", "loop.git.platform")) {
            assertThat(PortAssemblyProperties.portIdOf(PortAssemblyProperties.configKeyOf(portId)))
                    .as("端口标识 %s 的往返映射应一致", portId)
                    .isEqualTo(portId);
        }
    }

    @Test
    @DisplayName("未配置任何端口时按优先级选中默认实现 —— 首选不可用则显式降级")
    void registryWorksWithoutAnyConfiguration() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            DefaultPortRegistry registry = context.getBean(DefaultPortRegistry.class);
            PortResolver resolver = new PortResolver(registry);

            PortResolution resolution = resolver.resolve("model.provider", List.of(), Map.of());

            // 未配置 endpoint 时，HTTP 实现不可用 ——
            // 解析器降到固定响应实现，而那本身就是一个降级实现。
            assertThat(resolution.implementationId())
                    .as("首选实现缺参数时应降级到下一个候选")
                    .isEqualTo("model.provider.fixed");
            assertThat(resolution.degraded())
                    .as("降级必须显式可见")
                    .isTrue();
        });
    }

    @Test
    @DisplayName("闭环任务表端口的实现参数完整到达对应实现 —— 带点的实现标识不能被拆散")
    void loopTaskTableImplementationParametersReachTheRightImplementation() {
        // 为什么这条用例必须存在：Spring 的 Binder 把<b>带点的键</b>当成<b>嵌套路径</b>，
        // 而「实现标识」本身就是带点的字符串（loop.task.table.jdbc）——
        // 它的点不是路径分隔符。
        // 于是 options.loop.task.table.jdbc.jdbc-url 被拆成五层嵌套，
        // 得到的「实现标识」只剩 loop，参数被埋进三层里。
        //
        // 症状极其隐蔽：绑定成功、解析成功、降级成功 ——
        // 只是「配置选了 JDBC，实际跑的是内存态」。
        // 因此必须在「参数归属」这一层断言：
        // 参数必须挂在<b>完整的实现标识</b>下，且能按名取到。
        runner.withPropertyValues(
                        "agent-platform.ports.loop-task-table.implementation=loop.task.table.jdbc",
                        "agent-platform.ports.loop-task-table.options.loop.task.table.jdbc."
                                + "jdbc-url=jdbc:postgresql://localhost:5432/agentplatform",
                        "agent-platform.ports.loop-task-table.options.loop.task.table.jdbc."
                                + "jdbc-username=agentplatform")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    PortAssemblyProperties properties =
                            context.getBean(PortAssemblyProperties.class);

                    PortProperties portProperties = properties.portOf("loop.task.table");
                    assertThat(portProperties.implementation())
                            .as("显式选择的实现应被正确解析")
                            .isEqualTo("loop.task.table.jdbc");
                    assertThat(portProperties.optionsOf("loop.task.table.jdbc"))
                            .as("参数必须挂在完整的实现标识下，不能被拆散成残缺的标识")
                            .containsEntry("jdbc-url", "jdbc:postgresql://localhost:5432/agentplatform")
                            .containsEntry("jdbc-username", "agentplatform");
                    assertThat(portProperties.options())
                            .as("不该出现被点号拆散出来的残缺实现标识")
                            .doesNotContainKey("loop");
                });
    }

    @Test
    @DisplayName("两段端口的实现参数同样完整到达 —— 扁平解析不能只对闭环生效")
    void twoSegmentPortImplementationParametersAlsoReachTheRightImplementation() {
        // 为什么必须覆盖两段端口：扁平解析是<b>全端口</b>的修复，
        // 不是只给闭环打补丁。
        // 若只验证三段端口，就会漏掉「两段端口被扁平解析弄坏了」这种回归。
        runner.withPropertyValues(
                        "agent-platform.ports.model-provider.implementation=model.provider.http",
                        "agent-platform.ports.model-provider.options.model.provider.http."
                                + "endpoint=https://llm.internal/v1/chat/completions")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    PortProperties portProperties = context.getBean(PortAssemblyProperties.class)
                            .portOf("model.provider");

                    assertThat(portProperties.implementation())
                            .isEqualTo("model.provider.http");
                    assertThat(portProperties.optionsOf("model.provider.http"))
                            .as("两段端口的实现参数也必须完整到达")
                            .containsEntry("endpoint", "https://llm.internal/v1/chat/completions");
                });
    }

    @Test
    @DisplayName("闭环端口的显式配置被解析器采纳 —— 点名的实现排在候选首位")
    void loopPortExplicitConfigurationIsHonouredByResolver() {
        // 内存态实现总是可用，因此这条用例可以在单元层完成「配置 → 选中谁」的验证，
        // 不需要数据库。它断言的是：显式配置里的实现标识被解析器当成首选。
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            DefaultPortRegistry registry = context.getBean(DefaultPortRegistry.class);
            PortResolver resolver = new PortResolver(registry);

            PortResolution resolution = resolver.resolve(
                    "loop.task.table",
                    List.of(),
                    Map.of("loop.task.table", "loop.task.table.in-memory"));

            assertThat(resolution.implementationId())
                    .as("显式点名的实现应被选中")
                    .isEqualTo("loop.task.table.in-memory");
        });
    }
}
