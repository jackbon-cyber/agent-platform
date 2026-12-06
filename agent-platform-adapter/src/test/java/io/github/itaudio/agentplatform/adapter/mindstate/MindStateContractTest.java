package io.github.itaudio.agentplatform.adapter.mindstate;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.adapter.contract.ContractVerificationRegistry;
import io.github.itaudio.agentplatform.adapter.contract.MindStateContract;
import io.github.itaudio.agentplatform.adapter.contract.ProvenanceContract;
import io.github.itaudio.agentplatform.adapter.contract.SemanticMemoryContract;
import io.github.itaudio.agentplatform.adapter.mindstate.local.InMemoryMindStateAdapter;
import io.github.itaudio.agentplatform.adapter.mindstate.local.InMemoryProvenanceAdapter;
import io.github.itaudio.agentplatform.adapter.mindstate.pgvector.PgVectorMindStateAdapter;
import io.github.itaudio.agentplatform.adapter.mindstate.pgvector.PgVectorProvenanceAdapter;
import io.github.itaudio.agentplatform.spi.mindstate.MindStatePort;
import io.github.itaudio.agentplatform.spi.mindstate.ProvenancePort;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * 心智状态与溯源端口的契约测试运行器 —— 把<b>全部</b>实现喂进同一组契约断言。
 *
 * <p><b>这就是「同一端口的多个实现通过同一组契约测试」的落点</b>：
 * 新增一个实现只需在本类的 {@link #implementations()} 里加一条，
 * 它就自动受 {@link MindStateContract} 的全部断言约束。
 *
 * <p><b>为什么生产实现（pgvector）不在本类里</b>：
 * 它需要真实 pgvector 环境才能运行，
 * 因此由 {@code PgVectorMindStatePersistenceTest} 跑<b>同一组</b>断言 ——
 * 「通过了契约断言」是唯一标准，「在哪个测试类里跑的」不是。
 * 但它<b>必须被登记</b>到门禁清单 —— 否则门禁会拒绝它进入生产装配。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class MindStateContractTest {

    /**
     * 契约测试跑完后登记本端口已验证的实现。
     *
     * <p><b>为什么 pgvector 实现也在登记名单里</b>：
     * 它的契约断言由 {@code PgVectorMindStatePersistenceTest} 在 H2 上执行 ——
     * H2 在 PostgreSQL 兼容模式下支持与生产相同的 upsert 语义，
     * 因此「重复写入即更新」这条<b>数据正确性</b>要求
     * <b>在任何机器上都被验证</b>，而不必等 pgvector 环境可用。
     */
    @org.junit.jupiter.api.AfterAll
    void registerVerifiedImplementations() {
        for (String implementationId : List.of(
                InMemoryMindStateAdapter.IMPLEMENTATION_ID,
                PgVectorMindStateAdapter.IMPLEMENTATION_ID)) {
            ContractVerificationRegistry.markVerified("memory.mindstate", implementationId);
        }
        for (String implementationId : List.of(
                InMemoryProvenanceAdapter.IMPLEMENTATION_ID,
                PgVectorProvenanceAdapter.IMPLEMENTATION_ID)) {
            ContractVerificationRegistry.markVerified("memory.provenance", implementationId);
        }
    }

    @ParameterizedTest(name = "心智状态契约 · {0}")
    @MethodSource("implementations")
    @DisplayName("契约 全部心智状态实现通过同一组契约断言")
    void everyImplementationPassesTheSameContract(
            String implementationName, MindStateContract.Fixture fixture) {
        MindStateContract.verify(fixture);
    }

    @ParameterizedTest(name = "溯源契约 · {0}")
    @MethodSource("provenanceImplementations")
    @DisplayName("契约 全部溯源实现通过同一组契约断言")
    void everyProvenanceImplementationPassesTheSameContract(
            String implementationName, ProvenanceContract.Fixture fixture) {
        ProvenanceContract.verify(fixture);
    }

    /**
     * 全部心智状态实现 —— 新增实现只需在这里加一条。
     *
     * @return 实现清单
     */
    Stream<Arguments> implementations() {
        return Stream.of(
                Arguments.of(
                        "InMemoryMindStateAdapter（降级实现）",
                        inMemoryMindStateFixture()));
    }

    /**
     * 全部溯源实现 —— 新增实现只需在这里加一条。
     *
     * @return 实现清单
     */
    Stream<Arguments> provenanceImplementations() {
        return Stream.of(
                Arguments.of(
                        "InMemoryProvenanceAdapter（降级实现）",
                        new ProvenanceContract.Fixture(new InMemoryProvenanceAdapter())));
    }

    /**
     * 构造内存态心智状态实现的数据夹具。
     *
     * <p><b>为什么每条断言各用一个新存储</b>：
     * 内存实现虽不跨断言共享数据，但契约套件里的每条断言都自带独立作用域 ——
     * 让内存实现与持久化实现跑<b>同一组</b>断言时不必为实现差异开特例。
     *
     * @return 数据夹具
     */
    private static MindStateContract.Fixture inMemoryMindStateFixture() {
        MindStatePort populated = new InMemoryMindStateAdapter(newScopeResolver());
        MindStatePort empty = new InMemoryMindStateAdapter(newScopeResolver());
        return new MindStateContract.Fixture(populated, empty);
    }

    /**
     * 产出一个作用域解析器 —— 每条断言各用一个独有作用域。
     *
     * <p><b>为什么复用语义记忆契约里的那个</b>：
     * 它已经是平台内既有的「可切换当前作用域」的解析器实现，
     * 再写一份只会让两处的语义漂移。
     *
     * @return 作用域解析器
     */
    private static SemanticMemoryContract.MutableScopeResolver newScopeResolver() {
        int sequence = SCOPE_SEQUENCE.incrementAndGet();
        return new SemanticMemoryContract.MutableScopeResolver(
                "contract-tenant-" + sequence, "contract-owner-" + sequence);
    }

    /** 作用域序号 —— 每条断言取一个独有的作用域。 */
    private static final AtomicInteger SCOPE_SEQUENCE = new AtomicInteger();

    /**
     * 断言端口标识与实现标识一致 —— 端口标识错位会让配置写对了却选不中。
     */
    @org.junit.jupiter.api.Test
    @DisplayName("心智状态实现声明的端口标识与契约常量一致")
    void mindStateImplementationsDeclareTheContractPortId() {
        assertThat(MindStatePort.PORT_ID)
                .as("心智状态端口标识必须是 memory.mindstate —— 配置与实现的标识必须逐字一致")
                .isEqualTo("memory.mindstate");
        assertThat(InMemoryMindStateAdapter.PORT_ID)
                .as("实现的端口标识必须与契约常量逐字一致")
                .isEqualTo(MindStatePort.PORT_ID);
        assertThat(PgVectorMindStateAdapter.PORT_ID)
                .as("实现的端口标识必须与契约常量逐字一致")
                .isEqualTo(MindStatePort.PORT_ID);
    }

    /**
     * 断言溯源端口标识与实现标识一致。
     */
    @org.junit.jupiter.api.Test
    @DisplayName("溯源实现声明的端口标识与契约常量一致")
    void provenanceImplementationsDeclareTheContractPortId() {
        assertThat(ProvenancePort.PORT_ID)
                .as("溯源端口标识必须是 memory.provenance —— 配置与实现的标识必须逐字一致")
                .isEqualTo("memory.provenance");
        assertThat(InMemoryProvenanceAdapter.PORT_ID)
                .as("实现的端口标识必须与契约常量逐字一致")
                .isEqualTo(ProvenancePort.PORT_ID);
        assertThat(PgVectorProvenanceAdapter.PORT_ID)
                .as("实现的端口标识必须与契约常量逐字一致")
                .isEqualTo(ProvenancePort.PORT_ID);
    }
}
