package io.github.itaudio.agentplatform.adapter.contract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.spi.memory.MemoryRecord;
import io.github.itaudio.agentplatform.spi.memory.MemoryScope;
import io.github.itaudio.agentplatform.spi.memory.ScopeResolver;
import io.github.itaudio.agentplatform.spi.memory.SemanticMemoryStorePort;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 语义记忆存储端口的可复用契约测试套件 —— 与具体实现无关。
 *
 * <p>本类是断言的单一来源：由参数化运行器把各实现逐个喂进来执行。
 * 新增实现只需加进参数清单，就自动受全部断言约束。
 *
 * <p>为什么断言用「夹具」而不是直接给实现：
 * 语义记忆的存取语义要求一个可切换作用域的解析器，
 * 而作用域隔离恰恰是本端口最需要被验证的部分 ——
 * 每个实现的构造方式不同（内存实现注入解析器，pgvector 实现还要注入连接工厂），
 * 断言因此只面对「一个已经就绪的存储 + 一个可切换的解析器」。
 *
 * <p>为什么每条断言用<b>各自独立的作用域</b>：
 * 这不是洁癖，而是被一次真实的契约测试失败逼出来的 ——
 * 持久化实现（pgvector）在断言之间<b>共享同一个数据库</b>，
 * 而内存实现每次都是全新实例。
 * 若各条断言共用同一个作用域，
 * 前一条断言写入的记录就会出现在后一条断言的「必须为空」检查里 ——
 * 于是契约结果会<b>取决于断言执行顺序</b>，
 * 而且换个实现顺序就换个结果，那不是契约，是巧合。
 * 用独立作用域后，每条断言只受自己的写入影响，
 * 与实现是否持久化无关。
 */
public final class SemanticMemoryContract {

    /** 作用域序号 —— 每条断言取一个独有的作用域。 */
    private static final AtomicInteger SCOPE_SEQUENCE = new AtomicInteger();

    /**
     * 私有构造 —— 本类是断言套件，不是可实例化的组件。
     */
    private SemanticMemoryContract() {
    }

    /**
     * 执行全部语义记忆契约断言。
     *
     * @param fixture 被测实现的数据夹具；不可为 {@code null}
     */
    public static void verify(Fixture fixture) {
        assertThat(fixture).as("数据夹具不能为空").isNotNull();
        writtenRecordCarriesScopeInformation(fixture);
        searchReturnsOnlyCurrentScopeRecords(fixture);
        crossTenantRecordsAreInvisible(fixture);
        crossOwnerRecordsAreInvisible(fixture);
        findAndForgetAreScopeConstrained(fixture);
        degradationStateIsDeclared(fixture);
        degradedImplementationsMustNotDeclareVectorDimension(fixture);
        nullContentIsRejected(fixture);
    }

    /**
     * 写入的记录必须带上当前作用域的归属信息。
     *
     * @param fixture 数据夹具
     */
    public static void writtenRecordCarriesScopeInformation(Fixture fixture) {
        MutableScopeResolver resolver = newScopeResolver();
        SemanticMemoryStorePort store = fixture.storeWithScope(resolver);

        MemoryRecord record = store.remember("一条语义记忆");

        assertThat(record.tenantId()).isEqualTo(resolver.currentScope().tenantId());
        assertThat(record.ownerKey()).isEqualTo(resolver.currentScope().ownerKey());
        assertThat(record.scope()).isEqualTo(resolver.currentScope());
    }

    /**
     * 检索只返回当前作用域的记录 —— 调用方没有传入过滤条件的机会。
     *
     * @param fixture 数据夹具
     */
    public static void searchReturnsOnlyCurrentScopeRecords(Fixture fixture) {
        MutableScopeResolver resolver = newScopeResolver();
        SemanticMemoryStorePort store = fixture.storeWithScope(resolver);
        store.remember("alice 的项目 Alpha 进展");
        resolver.switchTo(resolver.currentScope().tenantId(), "other-" + resolver.currentScope().ownerKey());
        store.remember("bob 的项目 Beta 进展");

        List<MemoryRecord> hits = store.search("进展", 10);

        assertThat(hits)
                .as("只应返回当前作用域（bob）的记录")
                .hasSize(1);
        assertThat(hits.get(0).ownerKey()).isEqualTo(resolver.currentScope().ownerKey());
    }

    /**
     * 跨租户的记录不可见 —— 作用域的两个维度都要过滤。
     *
     * @param fixture 数据夹具
     */
    public static void crossTenantRecordsAreInvisible(Fixture fixture) {
        MutableScopeResolver resolver = newScopeResolver();
        SemanticMemoryStorePort store = fixture.storeWithScope(resolver);
        store.remember("共享关键词的记忆");
        resolver.switchTo("other-tenant-" + resolver.currentScope().tenantId(),
                resolver.currentScope().ownerKey());

        assertThat(store.search("共享", 10))
                .as("同 ownerKey 不同 tenantId 也必须隔离")
                .isEmpty();
    }

    /**
     * 同租户内不同主体的记录不可见。
     *
     * @param fixture 数据夹具
     */
    public static void crossOwnerRecordsAreInvisible(Fixture fixture) {
        MutableScopeResolver resolver = newScopeResolver();
        SemanticMemoryStorePort store = fixture.storeWithScope(resolver);
        store.remember("共享关键词的记忆");
        resolver.switchTo(resolver.currentScope().tenantId(), "other-" + resolver.currentScope().ownerKey());

        assertThat(store.search("共享", 10))
                .as("同租户内不同主体也必须隔离")
                .isEmpty();
    }

    /**
     * 按标识读取与遗忘同样受作用域约束。
     *
     * @param fixture 数据夹具
     */
    public static void findAndForgetAreScopeConstrained(Fixture fixture) {
        MutableScopeResolver resolver = newScopeResolver();
        SemanticMemoryStorePort store = fixture.storeWithScope(resolver);
        MemoryRecord record = store.remember("alice 的私密记录");
        resolver.switchTo(resolver.currentScope().tenantId(), "other-" + resolver.currentScope().ownerKey());

        assertThat(store.find(record.id()))
                .as("读不到别的主体的记录")
                .isEmpty();
        assertThat(store.forget(record.id()))
                .as("不得删除别的主体的记录")
                .isFalse();
    }

    /**
     * 降级标记必须被声明，使降级事实可被运行期识别。
     *
     * @param fixture 数据夹具
     */
    public static void degradationStateIsDeclared(Fixture fixture) {
        SemanticMemoryStorePort store = fixture.storeWithScope(newScopeResolver());

        String degraded = store.capability()
                .attribute(SemanticMemoryStorePort.DEGRADED)
                .orElse(null);

        assertThat(degraded)
                .as("降级标记必须被声明 —— 否则降级事实无法与实现类名脱钩")
                .isNotNull();
        assertThat(degraded)
                .as("降级标记的取值必须是 true 或 false")
                .isIn("true", "false");
    }

    /**
     * 降级实现不得声明向量维度。
     *
     * <p>为什么这条断言在套件里而不在某个实现的测试里：
     * 「降级实现谎报向量维度」会让装配期的维度校验通过，
     * 而运行期检索出来的全是噪声 ——
     * 那是最难排查的一类问题：校验通过、服务正常、结果全错。
     * 这条约束与实现无关，只能写在与实现无关的套件里。
     *
     * @param fixture 数据夹具
     */
    public static void degradedImplementationsMustNotDeclareVectorDimension(Fixture fixture) {
        SemanticMemoryStorePort store = fixture.storeWithScope(newScopeResolver());
        boolean degraded = Boolean.parseBoolean(store.capability()
                .attribute(SemanticMemoryStorePort.DEGRADED)
                .orElse("false"));
        boolean declaresDimension = store.capability()
                .declares(PortCapability.VECTOR_DIMENSION);

        assertThat(degraded && declaresDimension)
                .as("降级实现不得声明向量维度 —— 谎报会让装配期维度校验通过却与运行期行为相反")
                .isFalse();
    }

    /**
     * 空内容被拒绝。
     *
     * @param fixture 数据夹具
     */
    public static void nullContentIsRejected(Fixture fixture) {
        SemanticMemoryStorePort store = fixture.storeWithScope(newScopeResolver());

        assertThatThrownBy(() -> store.remember(null))
                .as("空内容必须被拒绝")
                .isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * 产出一个<b>独一无二</b>的作用域解析器。
     *
     * <p>每条断言各用一个新作用域 —— 使断言之间互不影响，
     * 无论实现是进程内内存还是持久化数据库。
     *
     * @return 作用域解析器
     */
    private static MutableScopeResolver newScopeResolver() {
        int sequence = SCOPE_SEQUENCE.incrementAndGet();
        return new MutableScopeResolver("contract-tenant-" + sequence, "contract-owner-" + sequence);
    }

    /**
     * 数据夹具 —— 按给定作用域产出一个就绪的语义记忆存储。
     *
     * @param storeFactory 按作用域解析器产出存储的工厂
     */
    public record Fixture(StoreFactory storeFactory) {

        /**
         * 按给定作用域产出一个就绪的语义记忆存储。
         *
         * @param scopeResolver 作用域解析器
         * @return 语义记忆存储
         */
        public SemanticMemoryStorePort storeWithScope(ScopeResolver scopeResolver) {
            return storeFactory.create(scopeResolver);
        }
    }

    /**
     * 存储工厂 —— 按作用域解析器产出存储。
     *
     * <p>用接口而非具体类型，是为了让断言只面向端口，
     * 而各实现的具体构造（连接工厂、维度、方言）在运行器里各自解决。
     */
    @FunctionalInterface
    public interface StoreFactory {

        /**
         * 产出一个语义记忆存储。
         *
         * @param scopeResolver 作用域解析器
         * @return 语义记忆存储
         */
        SemanticMemoryStorePort create(ScopeResolver scopeResolver);
    }

    /**
     * 可切换当前作用域的解析器 —— 模拟「当前请求上下文」。
     */
    public static final class MutableScopeResolver implements ScopeResolver {

        /** 当前作用域。 */
        private MemoryScope scope;

        /**
         * 创建解析器。
         *
         * @param tenantId 租户标识；不可为空白
         * @param ownerKey 归属主体标识；不可为空白
         */
        public MutableScopeResolver(String tenantId, String ownerKey) {
            this.scope = new MemoryScope(tenantId, ownerKey);
        }

        @Override
        public MemoryScope currentScope() {
            return scope;
        }

        /**
         * 切换到新的作用域。
         *
         * @param tenantId 租户标识；不可为空白
         * @param ownerKey 归属主体标识；不可为空白
         */
        public void switchTo(String tenantId, String ownerKey) {
            this.scope = new MemoryScope(tenantId, ownerKey);
        }
    }
}
