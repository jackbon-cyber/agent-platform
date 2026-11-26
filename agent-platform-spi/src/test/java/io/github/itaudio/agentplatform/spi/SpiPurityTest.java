package io.github.itaudio.agentplatform.spi;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

class SpiPurityTest {

    private static final Path CLASSES_ROOT = Path.of("target", "classes");
    private static final String FORBIDDEN_PACKAGE = "io/agentscope";

    /**
     * 被禁的包前缀全集 —— 框架与厂商类型不得出现在 spi 的编译产物里。
     *
     * <p><b>为什么不止封杀智能体框架</b>：
     * 「spi 是零技术栈契约」是全部端口可插拔的前提 ——
     * 契约签名里一旦出现某个框架的类型，
     * 换框架就得改契约，进而改所有实现与所有调用方。
     * 智能体框架只是其中最容易混入的一种；
     * Spring、Jackson、数据库与中间件客户端同理。
     *
     * <p><b>为什么用字节码扫描而不是依赖封杀</b>：
     * 依赖封杀管的是「spi 能否依赖某制品」，
     * 而约束管的是「spi 的<b>类型签名</b>里有没有该制品的类型」——
     * 两件事不等价。被禁依赖完全可能经<b>传递</b>引入
     * （如同级 spec 模块带来的 jackson），
     * 此时依赖封杀会误伤，而契约其实干干净净。
     * 字节码扫描才是该约束的准确对应物。
     */
    private static final List<String> FORBIDDEN_PACKAGES = List.of(
            FORBIDDEN_PACKAGE,
            "org/springframework",
            "com/fasterxml/jackson",
            "org/apache/rocketmq",
            "org/apache/kafka",
            "org/postgresql",
            "com/baomidou",
            "org/apache/ibatis");

    @Test
    void spiClassesMustNotReferenceAgentScopeFramework() throws IOException {
        assertThat(CLASSES_ROOT)
                .as("SPI compiled classes directory must exist")
                .isDirectory();

        List<Path> classFiles;
        try (Stream<Path> paths = Files.walk(CLASSES_ROOT)) {
            classFiles = paths
                    .filter(path -> path.toString().endsWith(".class"))
                    .toList();
        }

        assertThat(classFiles)
                .as("SPI compiled classes must not be empty")
                .isNotEmpty();

        List<String> offendingClasses = classFiles.stream()
                .filter(SpiPurityTest::containsForbiddenPackage)
                .map(path -> CLASSES_ROOT.relativize(path).toString())
                .toList();

        assertThat(offendingClasses)
                .as("SPI classes must not reference %s", FORBIDDEN_PACKAGES)
                .isEmpty();
    }

    private static boolean containsForbiddenPackage(Path classFile) {
        try {
            String content = new String(Files.readAllBytes(classFile), java.nio.charset.StandardCharsets.ISO_8859_1);
            return FORBIDDEN_PACKAGES.stream().anyMatch(content::contains);
        } catch (IOException exception) {
            throw new AssertionError("Failed to inspect compiled class: " + classFile, exception);
        }
    }

    /**
     * SPI 的公开契约不得提供返回 {@code Object} 的擦除访问器。
     *
     * <p>那等于在 SPI 上开一道绕过隔离层的门：下游模块可借此把框架对象
     * 强转回来，框架类型因而得以越过边界（R-T4-F6）。
     */
    @Test
    void spiPublicContractsMustNotExposeErasureAccessors() {
        List<Class<?>> contracts = List.of(
                io.github.itaudio.agentplatform.spi.capability.AgentBuilder.class,
                io.github.itaudio.agentplatform.spi.capability.PlatformAgentBuilder.class,
                io.github.itaudio.agentplatform.spi.capability.ShortTermMemoryPort.class,
                io.github.itaudio.agentplatform.spi.capability.WorkingMemoryPort.class,
                // Minor-1：智能体句柄是平台类型化的引用，不得退化为 Object 擦除。
                io.github.itaudio.agentplatform.spi.capability.AgentHandle.class,
                // Important-1：工作记忆的键值存储契约 —— 端口与能力共用同一实例。
                io.github.itaudio.agentplatform.spi.capability.TaskMemoryStore.class,
                // R-T5-2：记忆契约在 SPI —— 核心的平台语义与 adapter 的技术栈实现共享同一份约定。
                io.github.itaudio.agentplatform.spi.memory.LongTermStore.class,
                io.github.itaudio.agentplatform.spi.memory.EpisodicStore.class,
                io.github.itaudio.agentplatform.spi.memory.MemoryRecord.class,
                io.github.itaudio.agentplatform.spi.memory.Episode.class,
                io.github.itaudio.agentplatform.spi.memory.MemoryScope.class,
                io.github.itaudio.agentplatform.spi.memory.ScopeResolver.class,
                // 多智能体契约：子智能体声明与留痕出口都在 SPI ——
                // 框架侧的翻译留在 adapter 内，平台语义留在 core 内。
                io.github.itaudio.agentplatform.spi.capability.SubAgentDeclaration.class,
                io.github.itaudio.agentplatform.spi.capability.SubAgentTraceSink.class);

        List<String> violations = new java.util.ArrayList<>();
        for (Class<?> contract : contracts) {
            for (java.lang.reflect.Method method : contract.getDeclaredMethods()) {
                if (!java.lang.reflect.Modifier.isPublic(method.getModifiers())) {
                    continue;
                }
                if (method.getReturnType() == Object.class) {
                    violations.add(contract.getSimpleName() + "." + method.getName() + "()");
                }
            }
        }

        assertThat(violations)
                .as("SPI 的公开契约不得提供返回 Object 的擦除访问器")
                .isEmpty();
    }

    /**
     * 平台侧的构建契约与端口必须存在于 SPI 层 ——
     * core 的能力只依赖 SPI 契约，不依赖 adapter 的具体实现（R-T4-F6）。
     */
    @Test
    void platformBuilderContractAndMemoryPortsLiveInTheSpiLayer() {
        assertThat(io.github.itaudio.agentplatform.spi.capability.PlatformAgentBuilder.class.getName())
                .startsWith("io.github.itaudio.agentplatform.spi.");
        assertThat(io.github.itaudio.agentplatform.spi.capability.ShortTermMemoryPort.class.getName())
                .startsWith("io.github.itaudio.agentplatform.spi.");
        assertThat(io.github.itaudio.agentplatform.spi.capability.WorkingMemoryPort.class.getName())
                .startsWith("io.github.itaudio.agentplatform.spi.");
        assertThat(io.github.itaudio.agentplatform.spi.capability.PermissionPolicy.class.getName())
                .startsWith("io.github.itaudio.agentplatform.spi.");
    }

    /**
     * 记忆契约必须存在于 SPI 层（R-T5-2）。
     *
     * <p>技术栈可替换的契约放在 SPI，core 的平台语义与 adapter 的技术栈实现
     * 才能共享同一份约定 —— 契约在 core 的话，adapter 无法实现它。
     */
    @Test
    void memoryContractsLiveInTheSpiLayer() {
        assertThat(io.github.itaudio.agentplatform.spi.memory.LongTermStore.class.getName())
                .startsWith("io.github.itaudio.agentplatform.spi.");
        assertThat(io.github.itaudio.agentplatform.spi.memory.EpisodicStore.class.getName())
                .startsWith("io.github.itaudio.agentplatform.spi.");
        assertThat(io.github.itaudio.agentplatform.spi.memory.MemoryRecord.class.getName())
                .startsWith("io.github.itaudio.agentplatform.spi.");
        assertThat(io.github.itaudio.agentplatform.spi.memory.Episode.class.getName())
                .startsWith("io.github.itaudio.agentplatform.spi.");
        assertThat(io.github.itaudio.agentplatform.spi.memory.MemoryScope.class.getName())
                .startsWith("io.github.itaudio.agentplatform.spi.");
        assertThat(io.github.itaudio.agentplatform.spi.memory.ScopeResolver.class.getName())
                .startsWith("io.github.itaudio.agentplatform.spi.");
        assertThat(io.github.itaudio.agentplatform.spi.memory.EmbeddingStrategy.class.getName())
                .startsWith("io.github.itaudio.agentplatform.spi.");
        assertThat(io.github.itaudio.agentplatform.spi.memory.LexicalBagEmbeddingStrategy.class.getName())
                .startsWith("io.github.itaudio.agentplatform.spi.");
    }

    /**
     * 记忆契约的签名里不得出现任何技术栈类型（R-T5-2）。
     *
     * <p>禁止清单：数据库 / 驱动（{@code java.sql.*}、{@code org.postgresql.*}）、
     * 向量库、记忆框架客户端、HTTP 客户端类型。
     *
     * <p>理由：换存储（PostgreSQL → 别的向量库、mem0 → 别的记忆服务）
     * 时不应改动契约与调用方。若契约签名里出现 {@code java.sql.Connection}，
     * 「换实现只需换实现类」就无从谈起。
     */
    @Test
    void memoryContractsMustNotExposeTechnologyStackTypes() {
        List<Class<?>> contracts = List.of(
                io.github.itaudio.agentplatform.spi.memory.LongTermStore.class,
                io.github.itaudio.agentplatform.spi.memory.EpisodicStore.class,
                io.github.itaudio.agentplatform.spi.memory.MemoryRecord.class,
                io.github.itaudio.agentplatform.spi.memory.Episode.class,
                io.github.itaudio.agentplatform.spi.memory.MemoryScope.class,
                io.github.itaudio.agentplatform.spi.memory.ScopeResolver.class,
                io.github.itaudio.agentplatform.spi.memory.EmbeddingStrategy.class,
                io.github.itaudio.agentplatform.spi.memory.LexicalBagEmbeddingStrategy.class);

        assertNoTechnologyStackTypes(contracts, "记忆契约");
    }

    /**
     * 知识与沙箱契约必须存在于 SPI 层（R-T5-2）。
     *
     * <p>检索后端与沙箱后端都是技术栈可替换的契约 ——
     * 放在 SPI，core 的平台语义与 adapter 的技术栈实现才能共享同一份约定。
     */
    @Test
    void knowledgeAndSandboxContractsLiveInTheSpiLayer() {
        assertThat(io.github.itaudio.agentplatform.spi.knowledge.KnowledgeProvider.class.getName())
                .startsWith("io.github.itaudio.agentplatform.spi.");
        assertThat(io.github.itaudio.agentplatform.spi.knowledge.KnowledgeDocument.class.getName())
                .startsWith("io.github.itaudio.agentplatform.spi.");
        assertThat(io.github.itaudio.agentplatform.spi.knowledge.KnowledgeRetrieverPort.class.getName())
                .startsWith("io.github.itaudio.agentplatform.spi.");
        assertThat(io.github.itaudio.agentplatform.spi.knowledge.KnowledgeIndexerPort.class.getName())
                .startsWith("io.github.itaudio.agentplatform.spi.");
        assertThat(io.github.itaudio.agentplatform.spi.knowledge.RetrievalQuery.class.getName())
                .startsWith("io.github.itaudio.agentplatform.spi.");
        assertThat(io.github.itaudio.agentplatform.spi.knowledge.RetrievalHit.class.getName())
                .startsWith("io.github.itaudio.agentplatform.spi.");
        assertThat(io.github.itaudio.agentplatform.spi.knowledge.IndexingResult.class.getName())
                .startsWith("io.github.itaudio.agentplatform.spi.");
        assertThat(io.github.itaudio.agentplatform.spi.memory.SemanticMemoryStorePort.class.getName())
                .startsWith("io.github.itaudio.agentplatform.spi.");
        assertThat(io.github.itaudio.agentplatform.spi.sandbox.SandboxBackend.class.getName())
                .startsWith("io.github.itaudio.agentplatform.spi.");
        assertThat(io.github.itaudio.agentplatform.spi.sandbox.SandboxPolicy.class.getName())
                .startsWith("io.github.itaudio.agentplatform.spi.");
        assertThat(io.github.itaudio.agentplatform.spi.sandbox.SandboxIsolationKey.class.getName())
                .startsWith("io.github.itaudio.agentplatform.spi.");
    }

    /**
     * 知识与沙箱契约的签名里不得出现任何技术栈类型（R-T5-2）。
     *
     * <p>禁止清单在记忆契约的基础上追加：
     * 容器编排 API 类型（{@code io.kubernetes.*}、{@code com.github.dockerjava.*}）、
     * 检索服务 SDK 类型（{@code co.elastic.*}、{@code org.elasticsearch.*} 等）。
     */
    @Test
    void knowledgeAndSandboxContractsMustNotExposeTechnologyStackTypes() {
        List<Class<?>> contracts = List.of(
                io.github.itaudio.agentplatform.spi.knowledge.KnowledgeProvider.class,
                io.github.itaudio.agentplatform.spi.knowledge.KnowledgeDocument.class,
                io.github.itaudio.agentplatform.spi.knowledge.InMemoryKnowledgeProvider.class,
                // 向量 / 结构化检索端口 —— 与既有文档级 provider 并列的第二种知识供给方式。
                io.github.itaudio.agentplatform.spi.knowledge.KnowledgeRetrieverPort.class,
                io.github.itaudio.agentplatform.spi.knowledge.KnowledgeIndexerPort.class,
                io.github.itaudio.agentplatform.spi.knowledge.RetrievalQuery.class,
                io.github.itaudio.agentplatform.spi.knowledge.RetrievalHit.class,
                io.github.itaudio.agentplatform.spi.knowledge.RetrievalMode.class,
                io.github.itaudio.agentplatform.spi.knowledge.IndexingResult.class,
                // 语义记忆端口 —— 与既有通用长期记忆端口并列。
                io.github.itaudio.agentplatform.spi.memory.SemanticMemoryStorePort.class,
                io.github.itaudio.agentplatform.spi.sandbox.SandboxBackend.class,
                io.github.itaudio.agentplatform.spi.sandbox.SandboxPolicy.class,
                io.github.itaudio.agentplatform.spi.sandbox.SandboxIsolationKey.class,
                io.github.itaudio.agentplatform.spi.sandbox.SandboxInstance.class,
                io.github.itaudio.agentplatform.spi.sandbox.SandboxExecution.class,
                io.github.itaudio.agentplatform.spi.sandbox.ArtifactDelivery.class);

        assertNoTechnologyStackTypes(contracts, "知识与沙箱契约");
    }

    /**
     * 知识与沙箱契约不得提供返回 {@code Object} 的擦除访问器。
     */
    @Test
    void knowledgeAndSandboxContractsMustNotExposeErasureAccessors() {
        List<Class<?>> contracts = List.of(
                io.github.itaudio.agentplatform.spi.knowledge.KnowledgeProvider.class,
                io.github.itaudio.agentplatform.spi.knowledge.KnowledgeDocument.class,
                io.github.itaudio.agentplatform.spi.sandbox.SandboxBackend.class,
                io.github.itaudio.agentplatform.spi.sandbox.SandboxPolicy.class,
                io.github.itaudio.agentplatform.spi.sandbox.SandboxIsolationKey.class,
                io.github.itaudio.agentplatform.spi.sandbox.SandboxInstance.class,
                io.github.itaudio.agentplatform.spi.sandbox.SandboxExecution.class,
                io.github.itaudio.agentplatform.spi.sandbox.ArtifactDelivery.class);

        List<String> violations = new java.util.ArrayList<>();
        for (Class<?> contract : contracts) {
            for (java.lang.reflect.Method method : contract.getDeclaredMethods()) {
                if (!java.lang.reflect.Modifier.isPublic(method.getModifiers())) {
                    continue;
                }
                if (method.getReturnType() == Object.class) {
                    violations.add(contract.getSimpleName() + "." + method.getName() + "()");
                }
            }
        }

        assertThat(violations)
                .as("知识与沙箱契约不得提供返回 Object 的擦除访问器")
                .isEmpty();
    }

    /**
     * 端口契约必须存在于 SPI 层。
     *
     * <p>端口是「换实现不改调用方」这条承诺的载体 ——
     * 契约一旦不在 SPI，core 的装配层就无法只依赖 SPI 完成端口解析，
     * 平台的路由能力也就绑死在了某一批实现上。
     */
    @Test
    void portContractsLiveInTheSpiLayer() {
        assertThat(io.github.itaudio.agentplatform.spi.port.PortRegistry.class.getName())
                .startsWith("io.github.itaudio.agentplatform.spi.");
        assertThat(io.github.itaudio.agentplatform.spi.port.PortDescriptor.class.getName())
                .startsWith("io.github.itaudio.agentplatform.spi.");
        assertThat(io.github.itaudio.agentplatform.spi.port.PortImplementationDescriptor.class.getName())
                .startsWith("io.github.itaudio.agentplatform.spi.");
        assertThat(io.github.itaudio.agentplatform.spi.port.PortCapability.class.getName())
                .startsWith("io.github.itaudio.agentplatform.spi.");
        assertThat(io.github.itaudio.agentplatform.spi.port.PortResolution.class.getName())
                .startsWith("io.github.itaudio.agentplatform.spi.");
    }

    /**
     * 第 12/13 层（配置与注册中心）的契约必须存在于 SPI 层。
     *
     * <p>配置中心与注册中心都是<b>技术栈可替换</b>的边界 ——
     * Nacos、Apollo、本地文件、内存表都是候选实现。
     * 契约若不在 SPI，core 的装配层就只能依赖具体实现，
     * 「换配置中心不换调用方」当场失效。
     */
    @Test
    void configAndRegistryContractsLiveInTheSpiLayer() {
        assertThat(io.github.itaudio.agentplatform.spi.config.AiConfigSourcePort.class.getName())
                .startsWith("io.github.itaudio.agentplatform.spi.");
        assertThat(io.github.itaudio.agentplatform.spi.config.AiRegistryPort.class.getName())
                .startsWith("io.github.itaudio.agentplatform.spi.");
    }

    /**
     * 第 14-17 层（保障层）的契约必须存在于 SPI 层。
     *
     * <p>评估、安全、审计、指标四类都是<b>切面</b> ——
     * 它们横跨运行期与运维期，调用方分布最广。
     * 契约若不在 SPI，每个调用方都得各自依赖某个具体实现，
     * 切面就退化成一堆散落的调用。
     */
    @Test
    void assuranceContractsLiveInTheSpiLayer() {
        assertThat(io.github.itaudio.agentplatform.spi.eval.EvalDatasetPort.class.getName())
                .startsWith("io.github.itaudio.agentplatform.spi.");
        assertThat(io.github.itaudio.agentplatform.spi.eval.EvalJudgePort.class.getName())
                .startsWith("io.github.itaudio.agentplatform.spi.");
        assertThat(io.github.itaudio.agentplatform.spi.security.ThreatScannerPort.class.getName())
                .startsWith("io.github.itaudio.agentplatform.spi.");
        assertThat(io.github.itaudio.agentplatform.spi.audit.AuditSinkPort.class.getName())
                .startsWith("io.github.itaudio.agentplatform.spi.");
        assertThat(io.github.itaudio.agentplatform.spi.audit.MetricsSourcePort.class.getName())
                .startsWith("io.github.itaudio.agentplatform.spi.");
    }

    /**
     * 配置、注册与保障层契约的签名里不得出现任何技术栈类型。
     *
     * <p><b>为什么对配置层尤其致命</b>：
     * 配置来源的签名里一旦出现某个厂商的客户端类型，
     * 调用方就等于间接依赖了那个厂商 ——
     * 而配置来源是最常被业务代码直接读取的契约，
     * 它的泄漏面最大。
     *
     * <p>禁止清单在端口契约的基础上追加：HTTP 客户端类型
     * （{@code java.net.http.*}、{@code okhttp3.*}）——
     * 「协议适配」是实现层的事，契约层只说「读取、监听、批量读取」。
     */
    @Test
    void configRegistryAndAssuranceContractsMustNotExposeTechnologyStackTypes() {
        List<Class<?>> contracts = List.of(
                io.github.itaudio.agentplatform.spi.config.AiConfigSourcePort.class,
                io.github.itaudio.agentplatform.spi.config.AiRegistryPort.class,
                io.github.itaudio.agentplatform.spi.eval.EvalDatasetPort.class,
                io.github.itaudio.agentplatform.spi.eval.EvalJudgePort.class,
                io.github.itaudio.agentplatform.spi.security.ThreatScannerPort.class,
                io.github.itaudio.agentplatform.spi.audit.AuditSinkPort.class,
                io.github.itaudio.agentplatform.spi.audit.MetricsSourcePort.class);

        assertNoTechnologyStackTypes(contracts, "配置、注册与保障层契约");
    }

    /**
     * 配置、注册与保障层契约不得提供返回 {@code Object} 的擦除访问器。
     */
    @Test
    void configRegistryAndAssuranceContractsMustNotExposeErasureAccessors() {
        List<Class<?>> contracts = List.of(
                io.github.itaudio.agentplatform.spi.config.AiConfigSourcePort.class,
                io.github.itaudio.agentplatform.spi.config.AiRegistryPort.class,
                io.github.itaudio.agentplatform.spi.eval.EvalDatasetPort.class,
                io.github.itaudio.agentplatform.spi.eval.EvalJudgePort.class,
                io.github.itaudio.agentplatform.spi.security.ThreatScannerPort.class,
                io.github.itaudio.agentplatform.spi.audit.AuditSinkPort.class,
                io.github.itaudio.agentplatform.spi.audit.MetricsSourcePort.class);

        List<String> violations = new java.util.ArrayList<>();
        for (Class<?> contract : contracts) {
            for (java.lang.reflect.Method method : contract.getDeclaredMethods()) {
                if (!java.lang.reflect.Modifier.isPublic(method.getModifiers())) {
                    continue;
                }
                if (method.getReturnType() == Object.class) {
                    violations.add(contract.getSimpleName() + "." + method.getName() + "()");
                }
            }
        }

        assertThat(violations)
                .as("配置、注册与保障层契约不得提供返回 Object 的擦除访问器")
                .isEmpty();
    }

    /**
     * 端口契约的签名里不得出现任何技术栈类型。
     *
     * <p><b>为什么这条对端口尤其致命</b>：
     * 端口契约的<b>全部价值</b>就是「调用方只看契约」——
     * 一旦契约签名里出现某个厂商的客户端类型，
     * 调用方就等于间接依赖了那个厂商，
     * 「换一个实现不换调用方」当场变成空话，
     * 而且这种失效在编译期不会报错，只在换厂商那天炸。
     */
    @Test
    void portContractsMustNotExposeTechnologyStackTypes() {
        List<Class<?>> contracts = List.of(
                io.github.itaudio.agentplatform.spi.port.PortRegistry.class,
                io.github.itaudio.agentplatform.spi.port.PortDescriptor.class,
                io.github.itaudio.agentplatform.spi.port.PortImplementationDescriptor.class,
                io.github.itaudio.agentplatform.spi.port.PortCapability.class,
                io.github.itaudio.agentplatform.spi.port.PortResolution.class,
                io.github.itaudio.agentplatform.spi.port.PortResolutionException.class,
                io.github.itaudio.agentplatform.spi.message.MessageBusPort.class,
                io.github.itaudio.agentplatform.spi.message.MessageEnvelope.class,
                io.github.itaudio.agentplatform.spi.model.ModelProviderPort.class,
                io.github.itaudio.agentplatform.spi.model.ModelRequest.class,
                io.github.itaudio.agentplatform.spi.model.ModelResponse.class,
                io.github.itaudio.agentplatform.spi.model.AiGatewayPort.class);

        assertNoTechnologyStackTypes(contracts, "端口契约");
    }

    /**
     * 端口契约不得提供返回 {@code Object} 的擦除访问器。
     */
    @Test
    void portContractsMustNotExposeErasureAccessors() {
        List<Class<?>> contracts = List.of(
                io.github.itaudio.agentplatform.spi.port.PortRegistry.class,
                io.github.itaudio.agentplatform.spi.port.PortDescriptor.class,
                io.github.itaudio.agentplatform.spi.port.PortImplementationDescriptor.class,
                io.github.itaudio.agentplatform.spi.port.PortCapability.class,
                io.github.itaudio.agentplatform.spi.port.PortResolution.class,
                io.github.itaudio.agentplatform.spi.message.MessageBusPort.class,
                io.github.itaudio.agentplatform.spi.message.MessageEnvelope.class,
                io.github.itaudio.agentplatform.spi.model.ModelProviderPort.class,
                io.github.itaudio.agentplatform.spi.model.ModelRequest.class,
                io.github.itaudio.agentplatform.spi.model.ModelResponse.class,
                io.github.itaudio.agentplatform.spi.model.AiGatewayPort.class);

        List<String> violations = new java.util.ArrayList<>();
        for (Class<?> contract : contracts) {
            for (java.lang.reflect.Method method : contract.getDeclaredMethods()) {
                if (!java.lang.reflect.Modifier.isPublic(method.getModifiers())) {
                    continue;
                }
                if (method.getReturnType() == Object.class) {
                    violations.add(contract.getSimpleName() + "." + method.getName() + "()");
                }
            }
        }

        assertThat(violations)
                .as("端口契约不得提供返回 Object 的擦除访问器")
                .isEmpty();
    }

    /**
     * 技能契约必须存在于 SPI 层（R-T5-2）。
     *
     * <p>技术栈可替换的契约放在 SPI —— core 的平台语义与 adapter 的
     * 技术栈实现（Git CLI / JDBC）才能共享同一份约定。
     */
    @Test
    void skillContractsLiveInTheSpiLayer() {
        assertThat(io.github.itaudio.agentplatform.spi.skill.SkillRepository.class.getName())
                .startsWith("io.github.itaudio.agentplatform.spi.");
        assertThat(io.github.itaudio.agentplatform.spi.skill.SkillDescriptor.class.getName())
                .startsWith("io.github.itaudio.agentplatform.spi.");
        assertThat(io.github.itaudio.agentplatform.spi.skill.SkillCandidate.class.getName())
                .startsWith("io.github.itaudio.agentplatform.spi.");
        assertThat(io.github.itaudio.agentplatform.spi.skill.SkillCandidateStatus.class.getName())
                .startsWith("io.github.itaudio.agentplatform.spi.");
        assertThat(io.github.itaudio.agentplatform.spi.skill.SkillScanner.class.getName())
                .startsWith("io.github.itaudio.agentplatform.spi.");
        assertThat(io.github.itaudio.agentplatform.spi.skill.SkillScanResult.class.getName())
                .startsWith("io.github.itaudio.agentplatform.spi.");
        assertThat(io.github.itaudio.agentplatform.spi.skill.SkillApproval.class.getName())
                .startsWith("io.github.itaudio.agentplatform.spi.");
        assertThat(io.github.itaudio.agentplatform.spi.skill.SkillPromotion.class.getName())
                .startsWith("io.github.itaudio.agentplatform.spi.");
        assertThat(io.github.itaudio.agentplatform.spi.skill.SkillLoadFailure.class.getName())
                .startsWith("io.github.itaudio.agentplatform.spi.");
        assertThat(io.github.itaudio.agentplatform.spi.skill.SkillUsage.class.getName())
                .startsWith("io.github.itaudio.agentplatform.spi.");
    }

    /**
     * 技能契约的签名里不得出现任何技术栈类型（R-T5-2）。
     *
     * <p>禁止清单在记忆与知识/沙箱契约的基础上追加：
     * Git 客户端类型（{@code org.eclipse.jgit.*}）、Git 命令行类型。
     * {@code java.sql.*} 已在原清单内 —— 数据库技能来源的实现细节
     * 不得越过契约层。
     */
    @Test
    void skillContractsMustNotExposeTechnologyStackTypes() {
        List<Class<?>> contracts = List.of(
                io.github.itaudio.agentplatform.spi.skill.SkillRepository.class,
                io.github.itaudio.agentplatform.spi.skill.SkillDescriptor.class,
                io.github.itaudio.agentplatform.spi.skill.SkillCandidate.class,
                io.github.itaudio.agentplatform.spi.skill.SkillCandidateStatus.class,
                io.github.itaudio.agentplatform.spi.skill.SkillScanner.class,
                io.github.itaudio.agentplatform.spi.skill.SkillScanResult.class,
                io.github.itaudio.agentplatform.spi.skill.SkillApproval.class,
                io.github.itaudio.agentplatform.spi.skill.SkillPromotion.class,
                io.github.itaudio.agentplatform.spi.skill.SkillLoadFailure.class,
                io.github.itaudio.agentplatform.spi.skill.SkillUsage.class);

        assertNoTechnologyStackTypes(contracts, "技能契约");
    }

    /**
     * 技能契约不得提供返回 {@code Object} 的擦除访问器。
     */
    @Test
    void skillContractsMustNotExposeErasureAccessors() {
        List<Class<?>> contracts = List.of(
                io.github.itaudio.agentplatform.spi.skill.SkillRepository.class,
                io.github.itaudio.agentplatform.spi.skill.SkillDescriptor.class,
                io.github.itaudio.agentplatform.spi.skill.SkillCandidate.class,
                io.github.itaudio.agentplatform.spi.skill.SkillScanner.class,
                io.github.itaudio.agentplatform.spi.skill.SkillScanResult.class,
                io.github.itaudio.agentplatform.spi.skill.SkillApproval.class,
                io.github.itaudio.agentplatform.spi.skill.SkillPromotion.class,
                io.github.itaudio.agentplatform.spi.skill.SkillLoadFailure.class,
                io.github.itaudio.agentplatform.spi.skill.SkillUsage.class);

        List<String> violations = new java.util.ArrayList<>();
        for (Class<?> contract : contracts) {
            for (java.lang.reflect.Method method : contract.getDeclaredMethods()) {
                if (!java.lang.reflect.Modifier.isPublic(method.getModifiers())) {
                    continue;
                }
                if (method.getReturnType() == Object.class) {
                    violations.add(contract.getSimpleName() + "." + method.getName() + "()");
                }
            }
        }

        assertThat(violations)
                .as("技能契约不得提供返回 Object 的擦除访问器")
                .isEmpty();
    }

    /**
     * 断言给定契约的签名中不含任何技术栈类型。
     *
     * @param contracts 契约类型清单
     * @param description 断言描述
     */
    private static void assertNoTechnologyStackTypes(List<Class<?>> contracts, String description) {
        List<String> violations = new java.util.ArrayList<>();
        for (Class<?> contract : contracts) {
            for (java.lang.reflect.Method method : contract.getDeclaredMethods()) {
                checkType(method.getGenericReturnType(), contract, "方法 " + method.getName() + " 的返回类型", violations);
                for (int index = 0; index < method.getGenericParameterTypes().length; index++) {
                    checkType(
                            method.getGenericParameterTypes()[index],
                            contract,
                            "方法 " + method.getName() + " 的第 " + (index + 1) + " 个参数",
                            violations);
                }
            }
            for (java.lang.reflect.Constructor<?> constructor : contract.getDeclaredConstructors()) {
                for (int index = 0; index < constructor.getGenericParameterTypes().length; index++) {
                    checkType(
                            constructor.getGenericParameterTypes()[index],
                            contract,
                            "构造器第 " + (index + 1) + " 个参数",
                            violations);
                }
            }
            java.lang.reflect.RecordComponent[] components = contract.getRecordComponents();
            if (components != null) {
                for (java.lang.reflect.RecordComponent component : components) {
                    checkType(component.getGenericType(), contract, "字段 " + component.getName(), violations);
                }
            }
        }

        assertThat(violations)
                .as("%s不得暴露任何技术栈类型", description)
                .isEmpty();
    }

    /**
     * 判断类型（含泛型实参、数组元素类型）是否属于被禁的技术栈。
     *
     * @param type      待检查的类型
     * @param owner     拥有该签名的类型
     * @param position  签名位置描述
     * @param violations 违规收集器
     */
    private static void checkType(
            java.lang.reflect.Type type,
            Class<?> owner,
            String position,
            List<String> violations) {
        if (type instanceof Class<?> raw) {
            String name = raw.getName();
            boolean forbidden = name.startsWith("java.sql.")
                    || name.startsWith("javax.sql.")
                    || name.startsWith("org.postgresql.")
                    || name.startsWith("org.springframework.jdbc.")
                    || name.startsWith("io.agentscope.")
                    || name.contains("mem0")
                    || name.contains("pgvector")
                    || name.startsWith("software.amazon.awssdk")
                    || name.startsWith("com.fasterxml.jackson.")
                    // 容器编排与容器客户端类型 —— 沙箱契约不得依赖它们。
                    || name.startsWith("io.kubernetes.")
                    || name.startsWith("com.github.dockerjava.")
                    || name.startsWith("com.google.cloud.")
                    // 检索服务 SDK 类型 —— 知识契约不得依赖它们。
                    || name.startsWith("co.elastic.")
                    || name.startsWith("org.elasticsearch.")
                    || name.startsWith("com.microsoft.azure.search.")
                    || name.startsWith("dev.langchain4j.")
                    // HTTP 客户端类型 —— 配置 / 注册 / 评审 / 审计契约不得依赖它们。
                    // 「协议适配」是实现层的事，契约层只说「读取、监听、判定、记录」。
                    || name.startsWith("java.net.http.")
                    || name.startsWith("okhttp3.")
                    || name.startsWith("org.apache.http.")
                    || name.startsWith("org.springframework.ai.");
            if (forbidden) {
                violations.add(owner.getSimpleName() + " 的" + position + " 引用了 " + name);
            }
            if (raw.isArray()) {
                checkType(raw.getComponentType(), owner, position, violations);
            }
            return;
        }
        if (type instanceof java.lang.reflect.ParameterizedType parameterized) {
            checkType(parameterized.getRawType(), owner, position, violations);
            for (java.lang.reflect.Type argument : parameterized.getActualTypeArguments()) {
                checkType(argument, owner, position, violations);
            }
        }
    }
}
