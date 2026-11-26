package io.github.itaudio.agentplatform.adapter.contract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.spi.config.AiConfigSourcePort;
import io.github.itaudio.agentplatform.spi.config.AiConfigSourcePort.ConfigChangeEvent;
import io.github.itaudio.agentplatform.spi.config.AiConfigSourcePort.ConfigSubscription;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * 配置来源端口的<b>可复用契约测试套件</b> —— 与具体实现无关。
 *
 * <p><b>本类是断言的单一来源</b>：它把「一个配置来源实现必须满足什么」
 * 写成一组静态断言方法，由参数化运行器
 * （{@code ConfigSourceContractTest}）把各实现逐个喂进来执行。
 * 新增实现只需加进参数清单，就自动受全部断言约束。
 *
 * <p><b>为什么「变更可感知」是契约级要求</b>：
 * 配置中心若只能读不能听，智能体会在旧配置下继续跑且无人知晓 ——
 * 这是平台级事故的经典形态。因此「监听 + 派发」必须被契约覆盖，
 * 而不是各实现自行决定做不做。
 *
 * <p><b>为什么传入的是工厂而不是实例</b>：
 * 每条断言都必须拿到<b>干净</b>的实现 ——
 * 监听注册过的实现带着订阅残留进入下一条断言时，
 * 「未变更不派发」这类断言就会失真。
 */
public final class ConfigSourceContract {

    /** 契约断言使用的配置键。 */
    public static final String KEY = "contract.key";

    /** 契约断言使用的另一配置键 —— 用于验证监听范围隔离。 */
    public static final String OTHER_KEY = "contract.other.key";

    /** 契约断言使用的配置值。 */
    public static final String VALUE = "contract-value";

    /** 契约断言使用的变更人标识。 */
    public static final String CHANGED_BY = "contract-actor";

    /** 契约断言使用的变更来源标识。 */
    public static final String SOURCE = "contract-source";

    /**
     * 私有构造 —— 本类是断言套件，不是可实例化的组件。
     */
    private ConfigSourceContract() {
    }

    /**
     * 执行全部配置来源契约断言。
     *
     * @param sourceFactory 产出干净实现实例的工厂；不可为 {@code null}
     */
    public static void verify(Supplier<AiConfigSourcePort> sourceFactory) {
        assertThat(sourceFactory).as("实现工厂不能为空").isNotNull();
        existingKeyCanBeRead(sourceFactory);
        missingKeyReadsAsEmpty(sourceFactory);
        batchReadReturnsEveryKey(sourceFactory);
        blankKeyIsRejected(sourceFactory);
        nullListenerIsRejected(sourceFactory);
        degradationStateIsDeclared(sourceFactory);
        changeEventCarriesAuditTrail(sourceFactory);
        subscriptionCanBeCancelledIdempotently(sourceFactory);
        closedSubscriptionReceivesNoFurtherEvents(sourceFactory);
        watchedKeyIsolationHolds(sourceFactory);
    }

    /**
     * 实现清单中必须同时存在降级实现与非降级实现。
     *
     * @param implementations 实现清单；不可为空
     */
    public static void implementationsMustIncludeBothDegradedAndProduction(
            List<Implementation> implementations) {
        assertThat(implementations)
                .as("实现清单不能为空 —— 否则降级实现的覆盖要求无从校验")
                .isNotEmpty();
        List<Implementation> degraded = implementations.stream()
                .filter(Implementation::declaresDegradation)
                .toList();
        List<Implementation> production = implementations.stream()
                .filter(implementation -> !implementation.declaresDegradation())
                .toList();

        assertThat(degraded)
                .as("实现清单中必须至少有一个降级实现 —— "
                        + "否则依赖不可用时平台将直接失败，降级机制形同虚设")
                .isNotEmpty();
        assertThat(production)
                .as("实现清单中必须至少有一个非降级实现 —— "
                        + "否则降级与非降级无从区分，能力声明失去判别力")
                .isNotEmpty();
    }

    /**
     * 一条实现清单条目 —— 实现名称与产出干净实例的工厂。
     *
     * @param name          实现名称；用于断言失败时定位
     * @param sourceFactory 产出干净实现实例的工厂
     */
    public record Implementation(String name, Supplier<AiConfigSourcePort> sourceFactory) {

        /**
         * 判断本实现是否声明自己是降级实现。
         *
         * @return 声明为降级实现返回 {@code true}
         */
        public boolean declaresDegradation() {
            return Boolean.parseBoolean(sourceFactory.get().capability()
                    .attribute(AiConfigSourcePort.DEGRADED)
                    .orElse(null));
        }
    }

    /**
     * 已存在的配置键必须能被读出。
     *
     * @param sourceFactory 实现工厂
     */
    public static void existingKeyCanBeRead(Supplier<AiConfigSourcePort> sourceFactory) {
        AiConfigSourcePort source = sourceFactory.get();

        String value = source.get(KEY);

        assertThat(value)
                .as("已存在的配置键必须能读出取值")
                .isNotNull();
    }

    /**
     * 不存在的配置键读出为空，而不是抛异常。
     *
     * <p><b>为什么「不存在」不是故障</b>：
     * 配置项的可选性由定义侧决定 ——
     * 「这个键没配」是正常状态，调用方据此走默认值分支。
     * 把它当异常抛出，会让「可选配置」变得不可用。
     *
     * @param sourceFactory 实现工厂
     */
    public static void missingKeyReadsAsEmpty(Supplier<AiConfigSourcePort> sourceFactory) {
        AiConfigSourcePort source = sourceFactory.get();

        assertThatCode(() -> source.get("contract.absent.key"))
                .as("不存在的配置键不得抛异常 —— 它是正常状态而非故障")
                .doesNotThrowAnyException();
    }

    /**
     * 批量读取必须覆盖全部已配置键。
     *
     * @param sourceFactory 实现工厂
     */
    public static void batchReadReturnsEveryKey(Supplier<AiConfigSourcePort> sourceFactory) {
        AiConfigSourcePort source = sourceFactory.get();

        Map<String, String> all = source.getAll();

        assertThat(all)
                .as("批量读取必须包含已存在的配置键")
                .containsKey(KEY);
    }

    /**
     * 空白配置键在读取时即被拒绝。
     *
     * @param sourceFactory 实现工厂
     */
    public static void blankKeyIsRejected(Supplier<AiConfigSourcePort> sourceFactory) {
        AiConfigSourcePort source = sourceFactory.get();

        assertThatThrownBy(() -> source.get("  "))
                .as("空白配置键必须被拒绝 —— 它不可能对应任何配置项")
                .isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * 空监听器必须被拒绝。
     *
     * @param sourceFactory 实现工厂
     */
    public static void nullListenerIsRejected(Supplier<AiConfigSourcePort> sourceFactory) {
        AiConfigSourcePort source = sourceFactory.get();

        assertThatThrownBy(() -> source.watch(KEY, null))
                .as("空监听器必须被拒绝 —— 否则变更会被静默丢弃")
                .isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * 降级标记必须被声明，使降级事实可被运行期识别。
     *
     * @param sourceFactory 实现工厂
     */
    public static void degradationStateIsDeclared(Supplier<AiConfigSourcePort> sourceFactory) {
        AiConfigSourcePort source = sourceFactory.get();
        String degraded = source.capability()
                .attribute(AiConfigSourcePort.DEGRADED)
                .orElse(null);

        assertThat(degraded)
                .as("降级标记必须被声明 —— 否则降级事实无法与实现类名脱钩")
                .isNotNull();
        assertThat(degraded)
                .as("降级标记的取值必须是 true 或 false")
                .isIn("true", "false");
    }

    /**
     * 变更事件必须携带变更人、前后值与来源。
     *
     * <p><b>这是 spec 对配置审计留痕的硬要求</b>：
     * 三项缺一，审计记录都无法回答「谁改的、改成了什么、从哪改的」。
     *
     * @param sourceFactory 实现工厂
     */
    public static void changeEventCarriesAuditTrail(Supplier<AiConfigSourcePort> sourceFactory) {
        ConfigChangeEvent event = new ConfigChangeEvent(
                KEY, "old-value", VALUE, CHANGED_BY, SOURCE, java.time.Instant.now());

        assertThat(event.changedBy())
                .as("变更事件必须携带变更人 —— 缺了它就无人可追责")
                .isEqualTo(CHANGED_BY);
        assertThat(event.oldValue())
                .as("变更事件必须携带变更前取值")
                .isEqualTo("old-value");
        assertThat(event.newValue())
                .as("变更事件必须携带变更后取值")
                .isEqualTo(VALUE);
        assertThat(event.source())
                .as("变更事件必须携带变更来源")
                .isEqualTo(SOURCE);
        assertThat(event.auditDetail())
                .as("审计细节文本必须包含前后值与来源 —— 审计记录据此可读")
                .contains("old-value")
                .contains(VALUE)
                .contains(SOURCE);
    }

    /**
     * 变更事件的必填项缺失时必须被拒绝。
     */
    public static void changeEventRejectsMissingFields() {
        java.time.Instant now = java.time.Instant.now();

        assertThatThrownBy(() -> new ConfigChangeEvent(
                "  ", "old", VALUE, CHANGED_BY, SOURCE, now))
                .as("空白配置键必须被拒绝")
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ConfigChangeEvent(
                KEY, "old", VALUE, "  ", SOURCE, now))
                .as("空白变更人必须被拒绝 —— 缺了它就无人可追责")
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ConfigChangeEvent(
                KEY, "old", VALUE, CHANGED_BY, "  ", now))
                .as("空白变更来源必须被拒绝")
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ConfigChangeEvent(
                KEY, "old", VALUE, CHANGED_BY, SOURCE, null))
                .as("空变更时刻必须被拒绝")
                .isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * 订阅句柄必须可取消，且重复取消不得抛异常。
     *
     * <p><b>为什么「取消幂等」是契约要求</b>：
     * 取消通常出现在 finally 块里 ——
     * 而 finally 块在异常路径上可能被执行多次。
     * 重复取消抛异常会掩盖真正的异常。
     *
     * @param sourceFactory 实现工厂
     */
    public static void subscriptionCanBeCancelledIdempotently(
            Supplier<AiConfigSourcePort> sourceFactory) {
        AiConfigSourcePort source = sourceFactory.get();
        ConfigSubscription subscription = source.watch(KEY, event -> { });

        assertThatCode(subscription::close)
                .as("首次取消订阅不得抛异常")
                .doesNotThrowAnyException();
        assertThatCode(subscription::close)
                .as("重复取消订阅不得抛异常 —— 否则会掩盖真正的异常")
                .doesNotThrowAnyException();
    }

    /**
     * 已取消的订阅不得再收到变更事件。
     *
     * @param sourceFactory 实现工厂
     */
    public static void closedSubscriptionReceivesNoFurtherEvents(
            Supplier<AiConfigSourcePort> sourceFactory) {
        AiConfigSourcePort source = sourceFactory.get();
        List<ConfigChangeEvent> received = new ArrayList<>();
        ConfigSubscription subscription = source.watchAll(received::add);
        subscription.close();

        source.refresh();

        assertThat(received)
                .as("已取消的订阅不得再收到事件 —— 监听不取消就等于永久泄漏")
                .isEmpty();
    }

    /**
     * 单键监听不得收到其他键的变更。
     *
     * @param sourceFactory 实现工厂
     */
    public static void watchedKeyIsolationHolds(Supplier<AiConfigSourcePort> sourceFactory) {
        AiConfigSourcePort source = sourceFactory.get();
        List<ConfigChangeEvent> received = new ArrayList<>();
        source.watch(KEY, received::add);

        source.refresh();

        assertThat(received)
                .as("单键监听只接收该键的变更 —— 否则订阅方会误判配置状态")
                .allSatisfy(event -> assertThat(event.key()).isEqualTo(KEY));
    }
}
