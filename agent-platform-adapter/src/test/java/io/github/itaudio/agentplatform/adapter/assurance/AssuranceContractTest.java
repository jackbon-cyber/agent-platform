package io.github.itaudio.agentplatform.adapter.assurance;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.adapter.audit.file.FileAuditSinkAdapter;
import io.github.itaudio.agentplatform.adapter.audit.local.LocalAuditSinkAdapter;
import io.github.itaudio.agentplatform.adapter.contract.AssuranceContract;
import io.github.itaudio.agentplatform.adapter.contract.ContractHttpServer;
import io.github.itaudio.agentplatform.adapter.contract.ContractVerificationRegistry;
import io.github.itaudio.agentplatform.adapter.eval.file.FileEvalDatasetAdapter;
import io.github.itaudio.agentplatform.adapter.eval.http.HttpEvalJudgeAdapter;
import io.github.itaudio.agentplatform.adapter.eval.local.LocalEvalDatasetAdapter;
import io.github.itaudio.agentplatform.adapter.eval.local.RuleEvalJudgeAdapter;
import io.github.itaudio.agentplatform.adapter.metrics.http.PrometheusMetricsSourceAdapter;
import io.github.itaudio.agentplatform.adapter.metrics.local.LocalMetricsSourceAdapter;
import io.github.itaudio.agentplatform.spi.audit.AuditSinkPort;
import io.github.itaudio.agentplatform.spi.eval.EvalDatasetPort;
import io.github.itaudio.agentplatform.spi.eval.EvalJudgePort;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * 保障层端口的契约测试运行器 —— 把<b>全部</b>实现喂进同一组契约断言。
 *
 * <p><b>为什么审计、评估、指标三类放在同一个运行器里</b>：
 * 三者的断言量都不大，拆成三个运行器会让「套件」这个概念显得笨重；
 * 而它们共享同一条主张 ——
 * <b>「不可篡改、不可沉默、有据可查」</b>。
 * 同一个运行器让这条主张的落点一目了然。
 *
 * <p><b>生产实现走真实 HTTP 往返或真实文件系统</b>：
 * 这些实现的正确性恰恰在「协议与持久化格式是否说得通」这一段 ——
 * mock 掉它们等于把这段验证删掉了。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AssuranceContractTest {

    /**
     * 契约测试跑完后登记本组端口已验证的实现。
     *
     * <p><b>为什么保障类端口要逐端口登记</b>：
     * 保障类（第 14/15/16/17 层）各有多个端口，
     * 每个端口的实现各自跑同一组断言 ——
     * 登记到端口维度上，门禁才能判断「某端口的实现是否都验证过」。
     *
     * <p><b>为什么显式写出端口标识而不是从实现标识推导</b>：
     * 实现标识的命名并不统一（{@code memory.semantic.in-memory}、
     * {@code security.threat.local}、{@code orchestration.skill.in-memory}）——
     * 去掉最后一段并不总是得到端口标识。
     * 推导规则一旦失准，登记就会落到错误的端口下，
     * 而门禁按端口核对时就会漏掉它。
     */
    @org.junit.jupiter.api.AfterAll
    void registerVerifiedImplementations() {
        for (String implementationId : List.of(
                LocalEvalDatasetAdapter.IMPLEMENTATION_ID,
                FileEvalDatasetAdapter.IMPLEMENTATION_ID)) {
            ContractVerificationRegistry.markVerified("eval.dataset", implementationId);
        }
        for (String implementationId : List.of(
                RuleEvalJudgeAdapter.IMPLEMENTATION_ID,
                HttpEvalJudgeAdapter.IMPLEMENTATION_ID)) {
            ContractVerificationRegistry.markVerified("eval.judge", implementationId);
        }
        for (String implementationId : List.of(
                LocalAuditSinkAdapter.IMPLEMENTATION_ID,
                FileAuditSinkAdapter.IMPLEMENTATION_ID)) {
            ContractVerificationRegistry.markVerified("audit.sink", implementationId);
        }
        for (String implementationId : List.of(
                LocalMetricsSourceAdapter.IMPLEMENTATION_ID,
                PrometheusMetricsSourceAdapter.IMPLEMENTATION_ID)) {
            ContractVerificationRegistry.markVerified("metrics.source", implementationId);
        }
    }

    /** 临时目录 —— 文件型实现的落盘位置建在它下面。 */
    @TempDir
    private Path temporaryDirectory;

    /** 评审服务与指标暴露的桩服务端。 */
    private ContractHttpServer server;

    @BeforeEach
    void startServer() throws IOException {
        server = new ContractHttpServer()
                .respond("/judge", """
                        {"metric":"semanticSimilarity","score":1.0,"reason":"完全一致","passed":true}""")
                .respond("/metrics", """
                        # HELP contract_metric 契约指标
                        # TYPE contract_metric gauge
                        contract_metric 42
                        """);
    }

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.close();
        }
    }

    @ParameterizedTest(name = "审计落地契约 · {0}")
    @MethodSource("auditSinkImplementations")
    @DisplayName("契约 全部审计落地实现通过同一组契约断言")
    void everyAuditSinkImplementationPassesTheSameContract(
            String implementationName, Supplier<AuditSinkPort> sinkFactory) {
        AssuranceContract.verifyAuditSink(sinkFactory);
    }

    @ParameterizedTest(name = "评估数据集契约 · {0}")
    @MethodSource("evalDatasetImplementations")
    @DisplayName("契约 全部评估数据集实现通过同一组契约断言")
    void everyEvalDatasetImplementationPassesTheSameContract(
            String implementationName, Supplier<EvalDatasetPort> datasetFactory) {
        AssuranceContract.verifyEvalDataset(datasetFactory);
    }

    @ParameterizedTest(name = "评估判定器契约 · {0}")
    @MethodSource("evalJudgeImplementations")
    @DisplayName("契约 全部评估判定器实现通过同一组契约断言")
    void everyEvalJudgeImplementationPassesTheSameContract(
            String implementationName, Supplier<EvalJudgePort> judgeFactory) {
        AssuranceContract.verifyEvalJudge(judgeFactory);
    }

    @ParameterizedTest(name = "指标采集契约 · {0}")
    @MethodSource("metricsImplementations")
    @DisplayName("契约 全部指标采集实现通过同一组契约断言")
    void everyMetricsImplementationPassesTheSameContract(
            String implementationName, Supplier<AssuranceContract.MetricsFixture> fixtureFactory) {
        AssuranceContract.verifyMetrics(fixtureFactory);
    }

    @Test
    @DisplayName("契约 样本必填项缺失时被拒绝")
    void blankSampleFieldsAreRejected() {
        AssuranceContract.blankVersionSampleIsRejected();
    }

    @Test
    @DisplayName("契约 判定分数超出归一化区间时被拒绝")
    void judgeScoreMustStayWithinNormalizedRange() {
        AssuranceContract.scoreMustStayWithinNormalizedRange();
    }

    /**
     * 全部审计落地实现。
     *
     * @return 实现清单
     */
    Stream<Arguments> auditSinkImplementations() {
        return Stream.of(
                Arguments.of(
                        "LocalAuditSinkAdapter（降级实现）",
                        (Supplier<AuditSinkPort>) LocalAuditSinkAdapter::new),
                Arguments.of(
                        "FileAuditSinkAdapter（生产实现）",
                        (Supplier<AuditSinkPort>) () -> new FileAuditSinkAdapter(
                                temporaryDirectory.resolve("audit-" + java.util.UUID.randomUUID()
                                        + ".log"),
                                temporaryDirectory.resolve("audit-archive-" + java.util.UUID.randomUUID()
                                        + ".log"))));
    }

    /**
     * 全部评估数据集实现。
     *
     * @return 实现清单
     */
    Stream<Arguments> evalDatasetImplementations() {
        return Stream.of(
                Arguments.of(
                        "LocalEvalDatasetAdapter（降级实现）",
                        (Supplier<EvalDatasetPort>) LocalEvalDatasetAdapter::new),
                Arguments.of(
                        "FileEvalDatasetAdapter（生产实现）",
                        (Supplier<EvalDatasetPort>) () -> new FileEvalDatasetAdapter(
                                writeDatasetDirectory())));
    }

    /**
     * 全部评估判定器实现。
     *
     * @return 实现清单
     */
    Stream<Arguments> evalJudgeImplementations() {
        return Stream.of(
                Arguments.of(
                        "RuleEvalJudgeAdapter（降级实现）",
                        (Supplier<EvalJudgePort>) RuleEvalJudgeAdapter::new),
                Arguments.of(
                        "HttpEvalJudgeAdapter（生产实现）",
                        (Supplier<EvalJudgePort>) () -> new HttpEvalJudgeAdapter(server.baseUri())));
    }

    /**
     * 全部指标采集实现。
     *
     * <p><b>为什么写入函数与实现实例必须绑成一对</b>：
     * 指标采集端口允许实现只读（拉取型实现的数据由被观测系统产生），
     * 但降级实现是<b>可写</b>的 ——
     * 契约套件据此驱动「有数据」的场景，而不把写入塞进端口签名。
     * 若两者各建一份，写入的数据会落在另一个实例里，
     * 被断言的实例永远读不到 ——
     * 那条断言就变成了一句空话。
     *
     * @return 实现清单
     */
    Stream<Arguments> metricsImplementations() {
        return Stream.of(
                Arguments.of(
                        "LocalMetricsSourceAdapter（降级实现）",
                        (Supplier<AssuranceContract.MetricsFixture>) () -> {
                            LocalMetricsSourceAdapter instance = new LocalMetricsSourceAdapter();
                            return new AssuranceContract.MetricsFixture(instance, instance::record);
                        }),
                Arguments.of(
                        "PrometheusMetricsSourceAdapter（生产实现）",
                        (Supplier<AssuranceContract.MetricsFixture>) () -> {
                            // 本机慢盘/高负载下回环抓取偶发超过生产默认 5 秒；契约验证的是协议与解析，
                            // 不是超时策略本身，故测试注入 30 秒请求超时（生产默认保持不变）。
                            PrometheusMetricsSourceAdapter instance =
                                    new PrometheusMetricsSourceAdapter(
                                            server.baseUri(),
                                            java.time.Duration.ofSeconds(30),
                                            PrometheusMetricsSourceAdapter.DEFAULT_WINDOW_CAPACITY);
                            return new AssuranceContract.MetricsFixture(instance, instance::record);
                        }));
    }

    /**
     * 写出一份契约测试用的数据集目录。
     *
     * @return 数据集目录
     */
    private Path writeDatasetDirectory() {
        try {
            Path directory = temporaryDirectory.resolve(
                    "datasets-" + java.util.UUID.randomUUID());
            Files.createDirectories(directory);
            Files.writeString(directory.resolve("v1.jsonl"),
                    "{\"id\":\"sample-1\",\"input\":\"ping\",\"expected\":\"pong\"}\n");
            return directory;
        } catch (IOException exception) {
            throw new IllegalStateException("契约测试数据集写入失败", exception);
        }
    }
}
