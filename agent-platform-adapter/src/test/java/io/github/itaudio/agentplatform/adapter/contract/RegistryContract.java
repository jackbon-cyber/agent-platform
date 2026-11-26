package io.github.itaudio.agentplatform.adapter.contract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.spi.config.AiRegistryPort;
import io.github.itaudio.agentplatform.spi.config.AiRegistryPort.InstanceRegistration;
import io.github.itaudio.agentplatform.spi.config.AiRegistryPort.RegisteredInstance;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * 注册中心端口的<b>可复用契约测试套件</b> —— 与具体实现无关。
 *
 * <p><b>本类是断言的单一来源</b>：
 * 它把「一个注册中心实现必须满足什么」写成一组静态断言方法，
 * 由参数化运行器（{@code RegistryContractTest}）把各实现逐个喂进来执行。
 *
 * <p><b>为什么「心跳只续期不注册」是契约要求</b>：
 * 若心跳能让未注册实例「活着」，
 * 一个忘记注册的实例就会存在于健康列表之外 ——
 * 调用方永远找不到它，而运维看到的心跳日志却一切正常。
 * 这个缺口必须由契约堵死。
 *
 * <p><b>为什么「注销幂等」是契约要求</b>：
 * 注销常出现在实例已经消失的清理路径上 ——
 * 那时它必须仍然成功返回，否则清理流程会被一个已死的实例卡住。
 */
public final class RegistryContract {

    /** 契约断言使用的服务名。 */
    public static final String SERVICE_NAME = "contract.service";

    /** 契约断言使用的另一服务名 —— 用于验证服务隔离。 */
    public static final String OTHER_SERVICE_NAME = "contract.other.service";

    /** 契约断言使用的实例标识。 */
    public static final String INSTANCE_ID = "contract-instance";

    /** 契约断言使用的另一实例标识。 */
    public static final String OTHER_INSTANCE_ID = "contract-other-instance";

    /** 契约断言使用的实例地址。 */
    public static final String ADDRESS = "127.0.0.1:8080";

    /** 契约断言使用的版本号。 */
    public static final String VERSION = "1.0.0";

    /**
     * 私有构造 —— 本类是断言套件，不是可实例化的组件。
     */
    private RegistryContract() {
    }

    /**
     * 执行全部注册中心契约断言。
     *
     * @param registryFactory 产出干净实现实例的工厂；不可为 {@code null}
     */
    public static void verify(Supplier<AiRegistryPort> registryFactory) {
        assertThat(registryFactory).as("实现工厂不能为空").isNotNull();
        registeredInstanceCanBeDiscovered(registryFactory);
        registrationIsIdempotent(registryFactory);
        deregistrationRemovesTheInstance(registryFactory);
        deregistrationIsIdempotent(registryFactory);
        heartbeatOfUnregisteredInstanceIsRejected(registryFactory);
        heartbeatKeepsTheInstanceHealthy(registryFactory);
        servicesAreIsolatedFromEachOther(registryFactory);
        versionPointerIsAbsentInitially(registryFactory);
        versionPointerCanBePublishedAndRead(registryFactory);
        blankArgumentsAreRejected(registryFactory);
        degradationStateIsDeclared(registryFactory);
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
     * @param name            实现名称；用于断言失败时定位
     * @param registryFactory 产出干净实现实例的工厂
     */
    public record Implementation(String name, Supplier<AiRegistryPort> registryFactory) {

        /**
         * 判断本实现是否声明自己是降级实现。
         *
         * @return 声明为降级实现返回 {@code true}
         */
        public boolean declaresDegradation() {
            return Boolean.parseBoolean(registryFactory.get().capability()
                    .attribute(AiRegistryPort.DEGRADED)
                    .orElse(null));
        }
    }

    /**
     * 注册后的实例必须能被发现。
     *
     * @param registryFactory 实现工厂
     */
    public static void registeredInstanceCanBeDiscovered(
            Supplier<AiRegistryPort> registryFactory) {
        AiRegistryPort registry = registryFactory.get();
        registry.register(registration(SERVICE_NAME, INSTANCE_ID));

        List<RegisteredInstance> discovered = registry.discover(SERVICE_NAME);

        assertThat(discovered)
                .as("注册后的实例必须能被发现")
                .hasSize(1);
        RegisteredInstance instance = discovered.get(0);
        assertThat(instance.instanceId()).isEqualTo(INSTANCE_ID);
        assertThat(instance.address()).isEqualTo(ADDRESS);
        assertThat(instance.serviceName()).isEqualTo(SERVICE_NAME);
    }

    /**
     * 重复注册同一实例必须更新而非报错。
     *
     * @param registryFactory 实现工厂
     */
    public static void registrationIsIdempotent(Supplier<AiRegistryPort> registryFactory) {
        AiRegistryPort registry = registryFactory.get();
        registry.register(registration(SERVICE_NAME, INSTANCE_ID));

        assertThatCode(() -> registry.register(registration(SERVICE_NAME, INSTANCE_ID)))
                .as("重复注册不得抛异常 —— 实例重启后以相同标识重新注册是常态")
                .doesNotThrowAnyException();

        assertThat(registry.discover(SERVICE_NAME))
                .as("重复注册不得产生重复实例")
                .hasSize(1);
    }

    /**
     * 注销后实例不得再被发现。
     *
     * @param registryFactory 实现工厂
     */
    public static void deregistrationRemovesTheInstance(Supplier<AiRegistryPort> registryFactory) {
        AiRegistryPort registry = registryFactory.get();
        registry.register(registration(SERVICE_NAME, INSTANCE_ID));

        registry.deregister(SERVICE_NAME, INSTANCE_ID);

        assertThat(registry.discover(SERVICE_NAME))
                .as("注销后的实例不得再被发现")
                .isEmpty();
    }

    /**
     * 注销一个不存在的实例不得抛异常。
     *
     * @param registryFactory 实现工厂
     */
    public static void deregistrationIsIdempotent(Supplier<AiRegistryPort> registryFactory) {
        AiRegistryPort registry = registryFactory.get();

        assertThatCode(() -> registry.deregister(SERVICE_NAME, INSTANCE_ID))
                .as("注销不存在的实例不得抛异常 —— 清理路径不能被已死的实例卡住")
                .doesNotThrowAnyException();
    }

    /**
     * 未注册实例的心跳必须被拒绝。
     *
     * @param registryFactory 实现工厂
     */
    public static void heartbeatOfUnregisteredInstanceIsRejected(
            Supplier<AiRegistryPort> registryFactory) {
        AiRegistryPort registry = registryFactory.get();

        assertThatThrownBy(() -> registry.heartbeat(SERVICE_NAME, INSTANCE_ID))
                .as("未注册实例的心跳必须被拒绝 —— 否则实例会「活着」却无法被发现")
                .isInstanceOf(AiRegistryPort.RegistryException.class);
    }

    /**
     * 心跳后实例必须仍在健康列表中。
     *
     * @param registryFactory 实现工厂
     */
    public static void heartbeatKeepsTheInstanceHealthy(Supplier<AiRegistryPort> registryFactory) {
        AiRegistryPort registry = registryFactory.get();
        registry.register(registration(SERVICE_NAME, INSTANCE_ID));

        registry.heartbeat(SERVICE_NAME, INSTANCE_ID);

        assertThat(registry.discover(SERVICE_NAME))
                .as("心跳续期后实例必须仍然是健康的")
                .hasSize(1);
    }

    /**
     * 服务之间必须互相隔离。
     *
     * @param registryFactory 实现工厂
     */
    public static void servicesAreIsolatedFromEachOther(
            Supplier<AiRegistryPort> registryFactory) {
        AiRegistryPort registry = registryFactory.get();
        registry.register(registration(SERVICE_NAME, INSTANCE_ID));

        assertThat(registry.discover(OTHER_SERVICE_NAME))
                .as("另一个服务不得发现本服务的实例")
                .isEmpty();
    }

    /**
     * 版本指针必须可设定并读回。
     *
     * @param registryFactory 实现工厂
     */
    public static void versionPointerCanBePublishedAndRead(
            Supplier<AiRegistryPort> registryFactory) {
        AiRegistryPort registry = registryFactory.get();

        registry.publishVersion(SERVICE_NAME, VERSION);

        Optional<String> version = registry.currentVersion(SERVICE_NAME);
        assertThat(version)
                .as("已设定的版本指针必须能读回")
                .contains(VERSION);
    }

    /**
     * 未设定版本时必须返回空而非报错。
     *
     * <p><b>为什么这条断言排在「可设定并读回」之前</b>：
     * 它断言的是<b>初始状态</b>——
     * 若排在设定之后，它测的就不再是「初始」而是「刚设过」。
     * 断言顺序不是随意的：每条断言各自独立的前提必须成立。
     *
     * @param registryFactory 实现工厂
     */
    public static void versionPointerIsAbsentInitially(Supplier<AiRegistryPort> registryFactory) {
        AiRegistryPort registry = registryFactory.get();

        assertThat(registry.currentVersion(SERVICE_NAME))
                .as("未设定版本指针时必须返回空")
                .isEmpty();
    }

    /**
     * 空白参数必须被拒绝。
     *
     * @param registryFactory 实现工厂
     */
    public static void blankArgumentsAreRejected(Supplier<AiRegistryPort> registryFactory) {
        AiRegistryPort registry = registryFactory.get();

        assertThatThrownBy(() -> registry.discover("  "))
                .as("空白服务名必须被拒绝")
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> registry.deregister(SERVICE_NAME, "  "))
                .as("空白实例标识必须被拒绝")
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> registry.publishVersion(SERVICE_NAME, "  "))
                .as("空白版本号必须被拒绝")
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> registration("  ", INSTANCE_ID))
                .as("空白服务名在构造注册请求时即被拒绝")
                .isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * 降级标记必须被声明，使降级事实可被运行期识别。
     *
     * @param registryFactory 实现工厂
     */
    public static void degradationStateIsDeclared(Supplier<AiRegistryPort> registryFactory) {
        AiRegistryPort registry = registryFactory.get();
        String degraded = registry.capability()
                .attribute(AiRegistryPort.DEGRADED)
                .orElse(null);

        assertThat(degraded)
                .as("降级标记必须被声明 —— 否则降级事实无法与实现类名脱钩")
                .isNotNull();
        assertThat(degraded)
                .as("降级标记的取值必须是 true 或 false")
                .isIn("true", "false");
    }

    /**
     * 构造契约测试用的注册请求。
     *
     * @param serviceName 服务名
     * @param instanceId  实例标识
     * @return 注册请求
     */
    public static InstanceRegistration registration(String serviceName, String instanceId) {
        return new InstanceRegistration(
                serviceName,
                instanceId,
                ADDRESS,
                java.util.Map.of("zone", "contract"),
                Duration.ofSeconds(30));
    }
}
